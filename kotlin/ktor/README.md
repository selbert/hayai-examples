# Hayai example client — Kotlin / Ktor

A minimal Ktor application (Netty server, CIO client) that calls the
[Hayai](https://hayai.ch/) document API as a machine client, for
modern JVM shops not writing Java syntax. Bearer-token attachment,
caching and the refresh-and-retry on `401` are handled by Ktor's own
client `Auth` plugin (`ktor-client-auth`); only the token exchange
itself is explicit code, for the reason explained below.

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
include is refused with `403`.

Ktor has no client-credentials grant client (and this hybrid grant —
`client_credentials` plus service-account username/app password, with
no client secret — is not a stock OAuth2 flow a generic OIDC library
models either), so the exchange above stays explicit in
`HayaiClient.fetchAccessToken()`. Everything after the exchange is the
framework's job, via the Ktor client `Auth` plugin's bearer provider:

- `loadTokens {}` runs the exchange and hands the JWT to the plugin
  as `BearerTokens(accessToken, refreshToken = null)` — this grant
  issues no refresh token, so there is nothing to put in the second
  slot. The plugin caches the token between requests; never request a
  token per document.
- `sendWithoutRequest {}` attaches the token to the first request
  already (scoped to the configured Hayai API origin, so the token is
  never sent to another host), instead of waiting for a `401` first.
- `refreshTokens {}` runs on a `401`: it re-exchanges the app password
  for a fresh JWT, and the plugin retries the failed request once with
  it. A second `401` is surfaced to the caller, not retried again.
- `BearerTokens` carries no expiry, so the example also remembers
  `expires_in` from the token response and clears the plugin's token
  cache shortly before expiry, forcing a proactive re-exchange on the
  next request instead of discovering the expiry through a `401`. The
  `401` refresh remains the fallback for revocation or clock skew.

One wiring detail matters: the token exchange must not go through the
client that has the `Auth` plugin installed — calling the token
endpoint from inside `loadTokens`/`refreshTokens` on that same client
deadlocks on the provider's token cache (and a token-endpoint `401`
would recurse into another refresh). The example therefore keeps a
separate token client with no `Auth` plugin and derives the API client
from it with `config {}`: same CIO engine and connection pool, separate
plugin pipeline, `Auth` only on the derived client. The callbacks
deliberately ignore `RefreshTokensParams.client` for the same reason.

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

Prerequisites: JDK 21 and Gradle 8+ (or generate the wrapper with `gradle wrapper`).

```bash
gradle run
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

- `401` / `403` — authentication or scope problem. The `Auth` plugin
  refreshes the token once on `401` and retries the call once; a
  second `401` surfaces as-is, and a `403` means your key is not
  entitled to that operation. If the token exchange itself fails —
  on the first call or during a `401` refresh, for example a revoked
  app password — that failure surfaces directly with the token
  endpoint's status and body, and the API call is not retried with a
  stale token.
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
gradle test
```

The tests stub HTTP (Ktor `MockEngine`, one engine shared by the token
client and the derived API client, exactly like production) and need no
live Hayai and no real credentials (placeholders only). They assert the
exact token form (including the absence of `client_secret` and of any
`Authorization` header on the token exchange), that the token is sent
on the first request and cached between requests, the proactive
re-exchange near expiry, and the refresh-once-and-retry behaviour on
`401` — including a `401` without a `WWW-Authenticate` header.

## Production notes

- Inject the app password from your secret store as an environment
  variable; never commit it, never paste it into a chat or ticket, and
  rotate it immediately if it may have been exposed. Creating a second
  key, switching over, then revoking the old one gives rotation
  without downtime.
- Revoking a key stops new JWTs immediately; JWTs already issued stay
  valid until their short expiry. Never log `Authorization` headers or
  token responses.
- Keep one shared HTTP client/engine with connection pooling and a hard
  timeout (the example uses 30 s); do not create a client per document.
  The token client and the derived API client in the example already
  share the one CIO engine and its pool.
- Do not reuse the machine client id in a browser, and never ship the
  app password to a browser. Human users sign in at
  [app.hayai.ch](https://app.hayai.ch/) directly.
- Manual smoke test: with a fresh API key (secret in your password
  manager only), start the example and call `/example/formats`, then
  detect/convert a sample document. Until that has been done for your
  tenant, treat the example as unverified against your deployment.

## Layout

```text
src/main/kotlin/ch/hayai/example/HayaiClient.kt  token exchange callbacks, Auth plugin wiring, operations
src/main/kotlin/ch/hayai/example/Main.kt         demo endpoints proxying to Hayai
src/test/kotlin/ch/hayai/example/                MockEngine tests, no live Hayai
```
