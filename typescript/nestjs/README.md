# Hayai example client — TypeScript / NestJS (Node 20+)

A minimal NestJS application that calls the
[Hayai](https://hayai.ch/) document API as a machine client. The token
exchange uses [`openid-client`](https://github.com/panva/openid-client)
v6; the document calls use the global `fetch` (Node 20+), so the same
service also works in plain Node without NestJS — only the
controller/module wiring is Nest-specific. openid-client v6 is
ESM-only, so the example is ESM throughout: `"type": "module"` in
`package.json`, `NodeNext` module resolution in `tsconfig.json`, and
`.js` extensions on relative imports. If you copy the service into a
CommonJS application, either convert that application to ESM or load
openid-client with a dynamic `import()` — a plain `require()` of it
does not work on Node 20.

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

In code, the grant is one openid-client call,
`client.clientCredentialsGrant(config, { username, password, scope })`,
where the configuration carries `client.None()` client authentication:
that is what puts `client_id` (and nothing secret) into the form body,
while the library adds `grant_type=client_credentials` itself. The
configuration is built manually from `HAYAI_TOKEN_URL` instead of using
OIDC discovery, deliberately: the shared example contract provides a
token endpoint, not an issuer identifier, and the issuer cannot be
derived from the token URL (Authentik issuer identifiers contain the
provider slug), so discovery would need a new configuration variable
plus an extra request that can fail before the grant even starts. The
manual configuration states exactly what this grant needs — token
endpoint, client id, no client secret — and nothing here discovers
metadata or validates an id_token. If your application later needs
id_token validation, switch to `client.discovery()` with the real
issuer identifier.

openid-client only talks to HTTPS endpoints by default. The example
relaxes that only when `HAYAI_TOKEN_URL` is `http://` on a loopback
host (local development and the mock tests); a clear-text token URL on
any other host is refused before any request is made, so the app
password cannot be sent unencrypted by accident. A token-endpoint
failure surfaces as the same `HayaiError` as a document failure, with
the HTTP status and body preserved (an OAuth error body such as
`invalid_grant`, or the raw body of a non-JSON error); a failure with
no HTTP response at all (timeout, TLS, refused clear-text endpoint)
becomes a `502` with error code `TOKEN_REQUEST_FAILED`, and the
underlying library error stays available as the error's `cause`.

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

Prerequisites: Node.js 20+ and npm.

```bash
npm install && npm run build && npm start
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
npm test
```

The tests stub HTTP and need no live Hayai and no real credentials
(placeholders only).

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
src/hayai.service.ts       token exchange, cache, document operations
src/example.controller.ts  demo endpoints proxying to Hayai
src/app.module.ts          wiring (settings from environment)
src/main.ts                raw-body bootstrap on port 8080
test/                      mock-HTTP tests (no live Hayai needed)
```
