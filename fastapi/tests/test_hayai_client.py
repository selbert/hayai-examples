"""Mock-HTTP tests: no live Hayai, no real credentials."""
import asyncio
import json

import httpx

from app.hayai_client import HayaiClient, HayaiError, HayaiSettings

SETTINGS = HayaiSettings(client_id="<client-id-placeholder>",
                         service_account="<service-account-placeholder>",
                         app_password="<app-password-placeholder>")


def run(coro):
    return asyncio.run(coro)


def make_client(handler):
    return HayaiClient(SETTINGS, transport=httpx.MockTransport(handler))


def token_response():
    return httpx.Response(200, json={"access_token": "test-jwt", "expires_in": 300})


def test_token_exchange_has_no_client_secret_and_bearer_is_sent():
    seen = {}

    def handler(request):
        if "auth.hayai.ch" in str(request.url):
            seen["token_body"] = request.content.decode()
            return token_response()
        seen["auth"] = request.headers.get("authorization")
        return httpx.Response(200, json=[{"id": "UBL_2_1"}])

    run(make_client(handler).formats())
    assert "client_secret" not in seen["token_body"]
    assert "grant_type=client_credentials" in seen["token_body"]
    assert seen["auth"] == "Bearer test-jwt"


def test_401_refreshes_token_exactly_once():
    calls = {"token": 0, "api": 0}

    def handler(request):
        if "auth.hayai.ch" in str(request.url):
            calls["token"] += 1
            return token_response()
        calls["api"] += 1
        return httpx.Response(401 if calls["api"] == 1 else 200, json={})

    run(make_client(handler).detect(b"<Invoice/>"))
    assert calls == {"token": 2, "api": 2}


def test_422_diagnostics_and_loss_warnings_surface():
    def handler(request):
        if "auth.hayai.ch" in str(request.url):
            return token_response()
        return httpx.Response(422, json={
            "status": 422, "errorCode": "VALIDATION_FAILED", "message": "refused",
            "diagnostics": [{"code": "LOSS_ATTACHMENT", "severity": "ERROR"}]})

    try:
        run(make_client(handler).convert_detailed(b"<Invoice/>", "UBL_2_1"))
        raise AssertionError("expected HayaiError")
    except HayaiError as exc:
        assert exc.status == 422
        assert exc.diagnostics[0]["code"] == "LOSS_ATTACHMENT"


def test_batch_shape():
    seen = {}

    def handler(request):
        if "auth.hayai.ch" in str(request.url):
            return token_response()
        seen["body"] = json.loads(request.content)
        return httpx.Response(200, json={"results": []})

    run(make_client(handler).convert_batch([b"<a/>", b"<b/>"], "UBL_2_1"))
    assert [i["clientReference"] for i in seen["body"]["items"]] == ["item-1", "item-2"]
