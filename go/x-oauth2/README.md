# Hayai example client — Go (x/oauth2 + standard library)

A Hayai machine client for platform teams and customer-hosted
sidecars. The OAuth2 token exchange uses the ecosystem client
`golang.org/x/oauth2/clientcredentials`; the document calls use the
standard library, with one shared `http.Client` providing connection
pooling for both.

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

In code that is a `clientcredentials.Config` with an empty
`ClientSecret`, `AuthStyle: oauth2.AuthStyleInParams` (so `client_id`
goes in the form, never HTTP Basic) and `EndpointParams` carrying the
service-account `username`/`password`. With an empty secret the
library omits `client_secret` from the form entirely — the tests
assert the exact form fields. The token cache and the refresh-once-
on-`401` retry stay in the example, because `oauth2.ReuseTokenSource`
cannot be invalidated after a `401`.

Note what is **not** in that request: a provider client secret.
Customers never receive one, and there is no raw `X-Api-Key` header.
The app password is scoped to your tenant and to the operations your
key was created for; request only the scopes your key is entitled to —
asking for more does not grant more, and an operation your key does not
include is refused with `403`. The JWT is cached until shortly before
expiry and the app password is re-exchanged to refresh it (this grant
has no refresh token; never request a token per document). On `401`
the example refreshes once and retries the call once.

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

Prerequisites: Go 1.23+. The one dependency,
`golang.org/x/oauth2` v0.30.0, is pinned in `go.mod`/`go.sum` (newer
x/oauth2 releases require a newer Go; bump both together).

```bash
go run .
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
  entitled to that operation.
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
go test ./...
```

The tests stub HTTP and need no live Hayai and no real credentials
(placeholders only). They assert the exact token form (including the
absence of `client_secret`), token caching, the single refresh on
`401`, and that token-endpoint errors surface with status and body.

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
hayai.go       token exchange, cache, document operations
main.go        demo endpoints proxying to Hayai
hayai_test.go  mock-HTTP tests (no live Hayai needed)
```
