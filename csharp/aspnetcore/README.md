# Hayai example client — C# / ASP.NET Core (.NET 8)

A minimal ASP.NET Core minimal-API application that calls the
[Hayai](https://hayai.ch/) document API as a machine client, using a
typed `HttpClient` registered through `IHttpClientFactory`,
`IOptions`-style configuration, and the ecosystem OAuth2 token
library [Duende.AccessTokenManagement](https://docs.duendesoftware.com/accesstokenmanagement/)
(Apache-2.0) for token acquisition, caching and renewal. Add Polly
resilience handlers at the `AddHttpClient` registration if your
platform standard requires them.

## How Hayai machine authentication works

When your Hayai API key is created (in the operator console or the
customer portal), you receive three values: a client id (an identifier,
not a secret), your per-tenant service-account username (for example
`hayai-<tenant>-<instance>-<suffix>`), and the app password (the secret,
shown exactly once; store it in your secret store).

Your application exchanges the username and app password for a
short-lived JWT at the identity provider's token endpoint, using the
OAuth2 `client_credentials` grant:

```http
POST https://auth.hayai.ch/application/o/token/
Content-Type: application/x-www-form-urlencoded

grant_type=client_credentials
&client_id=<client id>
&username=<service-account username>
&password=<app password>
&scope=hayai:detect hayai:validate hayai:parse hayai:convert
```

Note what is **not** in that request: a provider client secret.
Customers never receive one, and there is no raw `X-Api-Key` header.
The app password is scoped to your tenant and to the operations your
key was created for; request only the scopes your key is entitled to —
asking for more does not grant more, and an operation your key does not
include is refused with `403`. The JWT is cached until shortly before
expiry and the app password is re-exchanged to refresh it (this grant
has no refresh token; never request a token per document). On `401`
the example refreshes once and retries the call once.

### Why Duende.AccessTokenManagement, used this way

Hayai's hybrid grant (secret-less `client_credentials` plus extra
`username`/`password` form parameters) rules out most of the usual
.NET options:

- **Microsoft.Identity.Web / MSAL** — built for Microsoft Entra ID: a
  confidential client must present a client secret, certificate or
  signed assertion, scopes are `<resource>/.default`, and extra
  parameters can only be added as query parameters, not as the
  username/password form fields Hayai requires. MSAL's
  username/password API is the separate (deprecated) password grant,
  not this hybrid. Not usable here.
- **Duende.IdentityModel alone** — can build exactly this token
  request (arbitrary extra parameters, secret optional), but it is
  only the protocol layer: caching, expiry handling and 401 renewal
  would still be hand-written.
- **Duende.AccessTokenManagement 4.3.0** (Apache-2.0, targets
  net8.0) — the ecosystem token-lifecycle library on top of
  IdentityModel. It supports this grant directly: leave
  `ClientSecret` unset, set `ClientCredentialStyle.PostBody` so the
  public `client_id` travels in the form body with no Basic header,
  and add `username`/`password` via the client's `Parameters`. It
  then owns acquisition, caching (HybridCache with an expiry buffer)
  and forced renewal. The dependency is heavier than hand-rolled
  code — it pulls in IdentityModel, HybridCache and the Microsoft
  HTTP resilience stack — but it is the maintained, standard way to
  do this in ASP.NET Core, and the licence imposes no commercial
  restriction (unlike Duende IdentityServer, a different product).

One deliberate deviation: the library's fully automatic registration
(`AddClientCredentialsHttpClient`, a delegating handler plus a
resiliency retry) is **not** used. Verified against 4.3.0 with stub
handlers, its 401 retry re-sends the same cached token instead of
forcing a renewal, and a token-endpoint failure is swallowed so the
API request goes out without an `Authorization` header. Instead the
example calls `IClientCredentialsTokenManager` directly from
`HayaiClient`: the library still owns the whole token lifecycle,
while the single explicit 401 refresh-and-retry and the fail-closed
error surfacing stay visible and testable. If a future version fixes
the handler's renewal behaviour, switching to the automatic handler
is a registration-only change.

## Configuration

Configuration comes only from environment variables; no secret is ever
committed:

| Variable | Required | Meaning |
| --- | --- | --- |
| `HAYAI_CLIENT_ID` | yes | OAuth2 client id of the Hayai machine provider. |
| `HAYAI_SERVICE_ACCOUNT` | yes | Your per-tenant service-account username. |
| `HAYAI_APP_PASSWORD` | yes | The app password from API-key creation. Inject it from your secret store. |
| `HAYAI_API_URL` | no | Hayai API base URL (default `https://app.hayai.ch`). |
| `HAYAI_TOKEN_URL` | no | Token endpoint (default `https://auth.hayai.ch/application/o/token/`). |
| `HAYAI_SCOPES` | no | Comma-separated operation scopes to request (default: all four). |

```bash
export HAYAI_CLIENT_ID='<client id from API-key creation>'
export HAYAI_SERVICE_ACCOUNT='<service-account username>'
export HAYAI_APP_PASSWORD='<app password from your secret store>'
```

## Run the example

Prerequisites: .NET SDK 8.0 (pinned in `global.json`).

```bash
dotnet run --project HayaiExample
```

## Demo endpoints

The demo endpoints proxy to Hayai and pass its status code, body and
diagnostics back unchanged. They intentionally have **no authentication
of their own** — a local example, not a service to deploy as-is:
anyone who can reach them can spend your Hayai quota.

| Demo endpoint | Hayai call |
| --- | --- |
| `GET /example/formats` | `GET /api/v1/documents/formats` |
| `POST /example/detect` (raw document bytes) | `POST /api/v1/documents/detect` |
| `POST /example/validate` (raw document bytes) | `POST /api/v1/documents/validate` |
| `POST /example/parse` (raw document bytes) | `POST /api/v1/documents/parse` |
| `POST /example/preflight?targetFormat=UBL_2_1` | `POST /api/v1/documents/preflight` |
| `POST /example/convert?targetFormat=UBL_2_1` | `POST /api/v1/documents/convert/detailed` |

```bash
curl http://localhost:8080/example/formats
curl -X POST --data-binary @invoice.xml http://localhost:8080/example/detect
curl -X POST --data-binary @invoice.xml \
  'http://localhost:8080/example/preflight?targetFormat=UBL_2_1'
curl -X POST --data-binary @invoice.xml \
  'http://localhost:8080/example/convert?targetFormat=UBL_2_1'
```

The client class also shows one bounded batch conversion
(`POST /api/v1/documents/convert/batch`, each item with its own
`clientReference` and outcome).

## Errors, strictness and retries

Hayai validation is strict and fail-closed by default: an invalid
document, or a conversion that would lose information, is refused with
`422` and explicit structured diagnostics (including `LOSS_*`
warnings) instead of being silently degraded. Branch on the status and
surface those diagnostics; never flatten them into a generic error and
never swallow a `LOSS_*` entry.

- `401` / `403` — authentication or scope problem. The example
  refreshes the token once on `401`; a `403` means your key is not
  entitled to that operation. If the token exchange itself fails
  (for example a revoked or wrong app password), no document is sent:
  the call fails with a `401` `HayaiException` carrying the OAuth
  error code (such as `invalid_grant`) and description, because the
  token library surfaces those rather than the token endpoint's HTTP
  status and raw body. Hayai API errors pass through unchanged.
- `413` — payload limits (document or attachment too large).
- `422` — strict validation refused the document. Fix the document or
  the target; do not retry it blindly, it will fail the same way.
- Best-effort conversion (`failOnValidationError=false`) is an
  explicit opt-in only, and a deployment may refuse it with `403`.

Metering-aware retries: conversion has no external side effect, but a
retry re-executes the operation and is metered again. Retry only
transient transport failures, with a bounded count and backoff, and
only when paying for a possible duplicate execution is acceptable.

## Build and test

```bash
dotnet test
```

The tests stub HTTP and need no live Hayai and no real credentials
(placeholders only). They resolve the client through the real DI
registration and assert the exact token form (the five fields above,
no `client_secret`, no Basic header), token caching, the single 401
refresh with the freshly exchanged token, and fail-closed behaviour
when the token exchange is refused.

## Production notes

- Inject the app password from your secret store as an environment
  variable; never commit it, never paste it into a chat or ticket, and
  rotate it immediately if it may have been exposed. Creating a second
  key, switching over, then revoking the old one gives rotation
  without downtime.
- Revoking a key stops new JWTs immediately; JWTs already issued stay
  valid until their short expiry. Never log `Authorization` headers or
  token responses.
- Keep one shared HTTP client with connection pooling and a hard
  timeout (the example uses 30 s); do not create a client per document.
- Do not reuse the machine client id in a browser, and never ship the
  app password to a browser. Human users sign in at
  [app.hayai.ch](https://app.hayai.ch/) directly.
- Manual smoke test: with a fresh API key (secret in your password
  manager only), start the example and call `/example/formats`, then
  detect/convert a sample document. Until that has been done for your
  tenant, treat the example as unverified against your deployment.

## Layout

```text
HayaiExample/
  HayaiOptions.cs            environment-driven configuration
  HayaiClientRegistration.cs Duende token client + typed client registration
  HayaiClient.cs             typed client: Bearer attach, 401 retry, operations
  Program.cs                 demo endpoints proxying to Hayai
HayaiExample.Tests/ mock-HTTP tests (no live Hayai needed)
```
