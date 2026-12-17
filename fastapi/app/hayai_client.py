"""Hayai machine client: app-password exchange + document operations.

Authentication model (same in every Hayai example): your per-tenant
service-account username and app password are exchanged at the identity
provider for a short-lived Bearer JWT (OAuth2 client_credentials grant).
There is deliberately NO provider client secret and NO raw X-Api-Key
header; customers never receive a client secret.
"""
from __future__ import annotations

import os
import time
from dataclasses import dataclass, field

import httpx

DEFAULT_API_URL = "https://app.hayai.ch"
DEFAULT_TOKEN_URL = "https://auth.hayai.ch/application/o/token/"
DEFAULT_SCOPES = "hayai:detect hayai:validate hayai:parse hayai:convert"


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


class HayaiClient:
    def __init__(self, settings: HayaiSettings,
                 transport: httpx.AsyncBaseTransport | None = None):
        self._settings = settings
        self._http = httpx.AsyncClient(timeout=settings.timeout_seconds,
                                       transport=transport)
        self._token: str | None = None
        self._token_expires_at = 0.0

    async def aclose(self) -> None:
        await self._http.aclose()

    async def _access_token(self, force_refresh: bool = False) -> str:
        # Cache until shortly before expiry; re-exchanging the app
        # password IS the refresh (this grant has no refresh token).
        if not force_refresh and self._token and time.monotonic() < self._token_expires_at - 30:
            return self._token
        response = await self._http.post(self._settings.token_url, data={
            "grant_type": "client_credentials",
            "client_id": self._settings.client_id,
            "username": self._settings.service_account,
            "password": self._settings.app_password,
            "scope": self._settings.scopes,
            # deliberately no client_secret
        })
        if response.status_code != 200:
            raise HayaiError(response.status_code, response.text)
        payload = response.json()
        self._token = payload["access_token"]
        self._token_expires_at = time.monotonic() + float(payload.get("expires_in", 300))
        return self._token

    async def _request(self, method: str, path: str, **kwargs) -> httpx.Response:
        for attempt in (0, 1):  # refresh once on 401, never loop
            token = await self._access_token(force_refresh=attempt == 1)
            response = await self._http.request(
                method, f"{self._settings.api_url}{path}",
                headers={"Authorization": f"Bearer {token}"}, **kwargs)
            if response.status_code != 401 or attempt == 1:
                break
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
    async def formats(self) -> httpx.Response:
        return await self._request("GET", "/api/v1/documents/formats")

    async def detect(self, document: bytes) -> httpx.Response:
        return await self._request("POST", "/api/v1/documents/detect", content=document)

    async def validate(self, document: bytes) -> httpx.Response:
        return await self._request("POST", "/api/v1/documents/validate", content=document)

    async def parse(self, document: bytes) -> httpx.Response:
        return await self._request("POST", "/api/v1/documents/parse", content=document)

    async def preflight(self, document: bytes, target_format: str) -> httpx.Response:
        """Ask whether strict conversion would succeed, without converting."""
        return await self._request("POST", "/api/v1/documents/preflight", json={
            "content": document.decode("utf-8"), "targetFormat": target_format})

    async def convert_detailed(self, document: bytes, target_format: str,
                               fail_on_validation_error: bool = True) -> httpx.Response:
        """Detailed conversion: diagnostics/LOSS_* warnings stay visible.

        Strict is the default; best-effort (fail_on_validation_error=False)
        is an explicit opt-in and may be refused with 403 by deployments
        that lock it.
        """
        return await self._request("POST", "/api/v1/documents/convert/detailed", json={
            "content": document.decode("utf-8"), "targetFormat": target_format,
            "failOnValidationError": fail_on_validation_error})

    async def convert_batch(self, documents: list[bytes], target_format: str) -> httpx.Response:
        """One bounded batch; each item reports its own outcome."""
        items = [{"clientReference": f"item-{i + 1}",
                  "content": doc.decode("utf-8"), "targetFormat": target_format}
                 for i, doc in enumerate(documents)]
        return await self._request("POST", "/api/v1/documents/convert/batch",
                                   json={"items": items})
