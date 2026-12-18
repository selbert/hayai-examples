"""Hayai machine client: app-password exchange + document operations.

Authentication model (same in every Hayai example): your per-tenant
service-account username and app password are exchanged at the identity
provider for a short-lived Bearer JWT (OAuth2 client_credentials grant).
There is deliberately NO provider client secret and NO raw X-Api-Key
header; customers never receive a client secret.

The OAuth2 work itself -- token fetch, caching, Bearer header, and
renewal shortly before expiry -- is done by Authlib's
``AsyncOAuth2Client`` (the ecosystem OAuth/OIDC client; FastAPI's own
security helpers protect *your* API, they are not an outbound client).
This module has no FastAPI dependency, so the same shape ports directly
to Django or plain scripts.

Hayai's grant is a hybrid, so two small adaptations are needed on top
of Authlib, both in ``_HayaiOAuth2Client`` below:

1. Public client: ``client_secret=None`` with
   ``token_endpoint_auth_method="none"`` makes Authlib send only
   ``client_id`` in the token form -- no ``client_secret`` field and no
   HTTP Basic client authentication.
2. Extra grant parameters: Authlib's automatic client_credentials
   renewal re-calls ``fetch_token(grant_type="client_credentials")``
   with no extra parameters, so ``fetch_token`` is overridden to add
   ``username``/``password`` to *every* token request -- the initial
   exchange, the automatic renewal, and the forced refresh after a
   ``401`` all send the exact same form.
"""
from __future__ import annotations

import asyncio
import os
import time
from dataclasses import dataclass, field

import httpx2
from authlib.integrations.httpx_client import AsyncOAuth2Client

DEFAULT_API_URL = "https://app.hayai.ch"
DEFAULT_TOKEN_URL = "https://auth.hayai.ch/application/o/token/"
DEFAULT_SCOPES = "hayai:detect hayai:validate hayai:parse hayai:convert"
# Renew this many seconds before the JWT actually expires.
TOKEN_LEEWAY_SECONDS = 30


@dataclass(frozen=True)
class HayaiSettings:
    client_id: str
    service_account: str
    app_password: str  # secret: inject from your secret store, never commit
    api_url: str = DEFAULT_API_URL
    token_url: str = DEFAULT_TOKEN_URL
    scopes: str = DEFAULT_SCOPES
    timeout_seconds: float = 30.0

    @classmethod
    def from_env(cls) -> "HayaiSettings":
        missing = [n for n in ("HAYAI_CLIENT_ID", "HAYAI_SERVICE_ACCOUNT",
                               "HAYAI_APP_PASSWORD") if not os.environ.get(n)]
        if missing:  # fail closed at startup, not on the first document
            raise RuntimeError(f"missing required environment variables: {', '.join(missing)}")
        # HAYAI_SCOPES is comma-separated in the shared example contract;
        # the token endpoint wants space-separated scopes.
        scopes = os.environ.get("HAYAI_SCOPES", "").replace(",", " ").split()
        return cls(
            client_id=os.environ["HAYAI_CLIENT_ID"],
            service_account=os.environ["HAYAI_SERVICE_ACCOUNT"],
            app_password=os.environ["HAYAI_APP_PASSWORD"],
            api_url=os.environ.get("HAYAI_API_URL", DEFAULT_API_URL).rstrip("/"),
            token_url=os.environ.get("HAYAI_TOKEN_URL", DEFAULT_TOKEN_URL),
            scopes=" ".join(scopes) if scopes else DEFAULT_SCOPES,
        )


@dataclass
class HayaiError(Exception):
    """A non-2xx Hayai response, surfaced unchanged.

    401/403 = authentication/scope, 413 = payload limits, 422 = strict
    validation refused the document. `diagnostics` carries the structured
    entries (including LOSS_* warnings); never swallow them -- they are
    the reason a conversion was refused.
    """
    status: int
    body: str
    error_code: str | None = None
    diagnostics: list = field(default_factory=list)

    def __str__(self) -> str:
        return f"Hayai returned {self.status} ({self.error_code}): {self.body[:500]}"


class _HayaiOAuth2Client(AsyncOAuth2Client):
    """Authlib client configured for Hayai's hybrid machine grant.

    Authlib >= 1.8 powers its ``httpx_client`` integration with httpx2
    (the maintained httpx successor; the legacy-httpx fallback is
    deprecated), so the transport/response types here are httpx2 types.
    """

    def __init__(self, settings: HayaiSettings,
                 transport: httpx2.AsyncBaseTransport | None = None):
        self._service_account = settings.service_account
        self._app_password = settings.app_password
        super().__init__(
            client_id=settings.client_id,
            client_secret=None,  # customers never receive one
            # "none" = public client: Authlib puts client_id in the form
            # body and sends no client_secret / Basic credentials.
            token_endpoint_auth_method="none",
            scope=settings.scopes,
            leeway=TOKEN_LEEWAY_SECONDS,
            # Metadata Authlib's automatic renewal looks up: when the
            # cached token is expired (within leeway) and the grant is
            # client_credentials, it re-fetches from token_endpoint.
            token_endpoint=settings.token_url,
            grant_type="client_credentials",
            timeout=settings.timeout_seconds,
            transport=transport,
        )
        # Surface token-endpoint failures as HayaiError with the status
        # and body unchanged, instead of Authlib's OAuthError.
        self.register_compliance_hook(
            "access_token_response", self._check_token_response)

    async def fetch_token(self, url=None, body="", method="POST",
                          headers=None, auth=None, grant_type=None,
                          state=None, **kwargs):
        # The one place username/password enter the token form. Authlib
        # calls this for the initial exchange and for automatic renewal
        # (with only grant_type set), so both send the identical form:
        # grant_type, username, password, scope (from the constructor)
        # and client_id (added by the "none" auth method). Explicitly
        # defaulting grant_type matters: without it, Authlib would guess
        # the "password" grant from username+password being present.
        kwargs.setdefault("username", self._service_account)
        kwargs.setdefault("password", self._app_password)
        return await super().fetch_token(
            url, body=body, method=method, headers=headers, auth=auth,
            grant_type=grant_type or "client_credentials", state=state,
            **kwargs)

    def parse_response_token(self, resp):
        token = super().parse_response_token(resp)
        # Re-exchanging the app password IS the refresh; this grant has
        # no refresh token. Discard one if the provider ever sends it,
        # otherwise Authlib would renew with a refresh_token grant
        # (without username/password) instead of client_credentials.
        token.pop("refresh_token", None)
        if token.get("expires_at") is None:
            # No expiry in the response: do not cache forever.
            token["expires_at"] = int(time.time()) + 300
        return token

    @staticmethod
    def _check_token_response(resp: httpx2.Response) -> httpx2.Response:
        if resp.status_code != 200:
            raise HayaiError(resp.status_code, resp.text)
        try:
            payload = resp.json()
        except ValueError:
            payload = None
        if not isinstance(payload, dict) or not payload.get("access_token"):
            raise HayaiError(resp.status_code, resp.text)
        return resp


class HayaiClient:
    def __init__(self, settings: HayaiSettings,
                 transport: httpx2.AsyncBaseTransport | None = None):
        self._settings = settings
        self._oauth = _HayaiOAuth2Client(settings, transport=transport)
        # Serializes the initial fetch and forced 401 refreshes below;
        # Authlib serializes its own automatic renewal internally.
        self._token_lock = asyncio.Lock()

    async def aclose(self) -> None:
        await self._oauth.aclose()

    async def _fetch_initial_token(self) -> None:
        # Authlib's request() requires a token to already exist and then
        # renews it automatically when expired, so only the very first
        # exchange is triggered explicitly here.
        if self._oauth.token:
            return
        async with self._token_lock:
            if not self._oauth.token:
                await self._oauth.fetch_token()

    async def _refresh_after_401(self, stale_access_token: str | None) -> None:
        async with self._token_lock:
            current = (self._oauth.token or {}).get("access_token")
            if current != stale_access_token:
                return  # another caller already refreshed; reuse theirs
            await self._oauth.fetch_token()

    async def _request(self, method: str, path: str, **kwargs) -> httpx2.Response:
        for attempt in (0, 1):  # refresh once on 401, never loop
            if attempt == 0:
                await self._fetch_initial_token()
            # Authlib adds the Bearer header and, if the cached JWT is
            # expired or within the leeway window, renews it first by
            # re-exchanging the app password (see fetch_token above).
            response = await self._oauth.request(
                method, f"{self._settings.api_url}{path}", **kwargs)
            if response.status_code != 401 or attempt == 1:
                break
            # The token that was actually sent (automatic renewal inside
            # request() may have replaced it since the call started).
            sent = response.request.headers.get("authorization", "")
            await self._refresh_after_401(sent.removeprefix("Bearer ") or None)
        if response.status_code >= 400:
            error_code, diagnostics = None, []
            try:
                parsed = response.json()
                error_code = parsed.get("errorCode")
                diagnostics = parsed.get("diagnostics") or []
            except ValueError:
                pass
            raise HayaiError(response.status_code, response.text, error_code, diagnostics)
        return response

    # --- document operations (raw bytes in, Hayai response out) ---
    async def formats(self) -> httpx2.Response:
        return await self._request("GET", "/api/v1/documents/formats")

    async def detect(self, document: bytes) -> httpx2.Response:
        return await self._request("POST", "/api/v1/documents/detect", content=document)

    async def validate(self, document: bytes) -> httpx2.Response:
        return await self._request("POST", "/api/v1/documents/validate", content=document)

    async def parse(self, document: bytes) -> httpx2.Response:
        return await self._request("POST", "/api/v1/documents/parse", content=document)

    async def preflight(self, document: bytes, target_format: str) -> httpx2.Response:
        """Ask whether strict conversion would succeed, without converting."""
        return await self._request("POST", "/api/v1/documents/preflight", json={
            "content": document.decode("utf-8"), "targetFormat": target_format})

    async def convert_detailed(self, document: bytes, target_format: str,
                               fail_on_validation_error: bool = True) -> httpx2.Response:
        """Detailed conversion: diagnostics/LOSS_* warnings stay visible.

        Strict is the default; best-effort (fail_on_validation_error=False)
        is an explicit opt-in and may be refused with 403 by deployments
        that lock it.
        """
        return await self._request("POST", "/api/v1/documents/convert/detailed", json={
            "content": document.decode("utf-8"), "targetFormat": target_format,
            "failOnValidationError": fail_on_validation_error})

    async def convert_batch(self, documents: list[bytes], target_format: str) -> httpx2.Response:
        """One bounded batch; each item reports its own outcome."""
        items = [{"clientReference": f"item-{i + 1}",
                  "content": doc.decode("utf-8"), "targetFormat": target_format}
                 for i, doc in enumerate(documents)]
        return await self._request("POST", "/api/v1/documents/convert/batch",
                                   json={"items": items})
