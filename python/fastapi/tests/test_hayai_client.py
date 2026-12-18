"""Mock-HTTP tests: no live Hayai, no real credentials.

The mock transport is httpx2's, because Authlib >= 1.8 powers its
httpx_client integration with httpx2. Token requests are asserted as
an exact form: precisely the five Hayai fields, no client_secret, and
no Authorization header on the token request itself.
"""
import asyncio
import json
from urllib.parse import parse_qsl

import httpx2

from app.hayai_client import HayaiClient, HayaiError, HayaiSettings

SETTINGS = HayaiSettings(client_id="<client-id-placeholder>",
                         service_account="<service-account-placeholder>",
                         app_password="<app-password-placeholder>")

EXPECTED_TOKEN_FORM = {
    "grant_type": "client_credentials",
    "client_id": "<client-id-placeholder>",
    "username": "<service-account-placeholder>",
    "password": "<app-password-placeholder>",
    "scope": "hayai:detect hayai:validate hayai:parse hayai:convert",
}


def run(coro):
    return asyncio.run(coro)


def make_client(handler, settings=SETTINGS):
    return HayaiClient(settings, transport=httpx2.MockTransport(handler))


def token_response(access_token="test-jwt", expires_in=300, **extra):
    return httpx2.Response(200, json={
        "access_token": access_token, "token_type": "Bearer",
        "expires_in": expires_in, **extra})


def assert_exact_token_form(request):
    pairs = parse_qsl(request.content.decode())
    assert dict(pairs) == EXPECTED_TOKEN_FORM
    assert len(pairs) == len(EXPECTED_TOKEN_FORM)  # no duplicates/extras
    assert "client_secret" not in dict(pairs)
    assert request.headers.get("authorization") is None
    assert request.headers["content-type"].startswith(
        "application/x-www-form-urlencoded")


def is_token_request(request):
    return "auth.hayai.ch" in str(request.url)


def test_token_exchange_exact_form_no_client_secret_and_bearer_sent():
    seen = {}

    def handler(request):
        if is_token_request(request):
            assert_exact_token_form(request)
            seen["token_url"] = str(request.url)
            return token_response()
        seen["auth"] = request.headers.get("authorization")
        return httpx2.Response(200, json=[{"id": "UBL_2_1"}])

    run(make_client(handler).formats())
    assert seen["token_url"] == "https://auth.hayai.ch/application/o/token/"
    assert seen["auth"] == "Bearer test-jwt"


def test_custom_token_url_and_scopes_are_used():
    settings = HayaiSettings(
        client_id="<client-id-placeholder>",
        service_account="<service-account-placeholder>",
        app_password="<app-password-placeholder>",
        token_url="https://auth.example.test/custom/token/",
        scopes="hayai:detect hayai:convert")
    seen = {}

    def handler(request):
        if "auth.example.test" in str(request.url):
            seen["token_url"] = str(request.url)
            seen["form"] = dict(parse_qsl(request.content.decode()))
            return token_response()
        return httpx2.Response(200, json=[])

    run(make_client(handler, settings).formats())
    assert seen["token_url"] == "https://auth.example.test/custom/token/"
    assert seen["form"] == {**EXPECTED_TOKEN_FORM,
                             "scope": "hayai:detect hayai:convert"}


def test_token_is_cached_across_calls():
    calls = {"token": 0, "api": 0}

    def handler(request):
        if is_token_request(request):
            calls["token"] += 1
            return token_response()
        calls["api"] += 1
        assert request.headers.get("authorization") == "Bearer test-jwt"
        return httpx2.Response(200, json=[])

    async def two_calls():
        client = make_client(handler)
        await client.formats()
        await client.formats()
        await client.aclose()

    run(two_calls())
    assert calls == {"token": 1, "api": 2}


def test_automatic_renewal_reexchanges_username_and_password():
    # First JWT expires within the 30 s leeway, so Authlib must renew
    # it before the API call -- with the exact same token form, even
    # though the provider also sent a refresh_token (which Hayai's
    # grant does not use; renewal is a fresh client_credentials
    # exchange, never a refresh_token grant).
    calls = {"token": 0, "api_auth": []}

    def handler(request):
        if is_token_request(request):
            assert_exact_token_form(request)
            calls["token"] += 1
            if calls["token"] == 1:
                return token_response("jwt-1", expires_in=10,
                                      refresh_token="must-be-ignored")
            return token_response("jwt-2", expires_in=300)
        calls["api_auth"].append(request.headers.get("authorization"))
        return httpx2.Response(200, json=[])

    async def two_calls():
        client = make_client(handler)
        await client.formats()  # initial fetch + automatic renewal
        await client.formats()  # jwt-2 is cached, no third token call
        await client.aclose()

    run(two_calls())
    assert calls == {"token": 2,
                     "api_auth": ["Bearer jwt-2", "Bearer jwt-2"]}


def test_401_refreshes_token_exactly_once():
    calls = {"token": 0, "api_auth": []}

    def handler(request):
        if is_token_request(request):
            assert_exact_token_form(request)
            calls["token"] += 1
            return token_response(f"jwt-{calls['token']}")
        calls["api_auth"].append(request.headers.get("authorization"))
        status = 401 if len(calls["api_auth"]) == 1 else 200
        return httpx2.Response(status, json={})

    run(make_client(handler).detect(b"<Invoice/>"))
    assert calls == {"token": 2,
                     "api_auth": ["Bearer jwt-1", "Bearer jwt-2"]}


def test_second_401_surfaces_instead_of_looping():
    calls = {"token": 0, "api": 0}

    def handler(request):
        if is_token_request(request):
            calls["token"] += 1
            return token_response(f"jwt-{calls['token']}")
        calls["api"] += 1
        return httpx2.Response(401, json={"errorCode": "UNAUTHORIZED"})

    try:
        run(make_client(handler).detect(b"<Invoice/>"))
        raise AssertionError("expected HayaiError")
    except HayaiError as exc:
        assert exc.status == 401
        assert exc.error_code == "UNAUTHORIZED"
    assert calls == {"token": 2, "api": 2}


def test_token_endpoint_error_surfaces_as_hayai_error():
    def handler(request):
        if is_token_request(request):
            return httpx2.Response(400, json={"error": "invalid_grant"})
        raise AssertionError("API must not be called without a token")

    try:
        run(make_client(handler).formats())
        raise AssertionError("expected HayaiError")
    except HayaiError as exc:
        assert exc.status == 400
        assert "invalid_grant" in exc.body


def test_422_diagnostics_and_loss_warnings_surface():
    def handler(request):
        if is_token_request(request):
            return token_response()
        return httpx2.Response(422, json={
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
        if is_token_request(request):
            return token_response()
        seen["body"] = json.loads(request.content)
        return httpx2.Response(200, json={"results": []})

    run(make_client(handler).convert_batch([b"<a/>", b"<b/>"], "UBL_2_1"))
    assert [i["clientReference"] for i in seen["body"]["items"]] == ["item-1", "item-2"]
