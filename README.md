# Hayai examples

Sample machine clients for the [Hayai](https://hayai.ch/) document API,
one per stack. Each example is a small standalone application with
demo endpoints (`/example/formats`, `/example/detect`,
`/example/convert`, and in the newer examples also validate, parse,
preflight and batch) that proxy to Hayai, so you can try the
authenticated integration with curl and then copy the authentication
setup into your own application.

| Example | Stack | Authentication |
| --- | --- | --- |
| [`quarkus/`](quarkus/) | Quarkus 4 | Plain `quarkus-oidc-client` configuration plus `@OidcClientFilter`; no token-handling code. |
| [`jakartaee/`](jakartaee/) | Pure Jakarta EE 11 | Spec-only CDI + Jakarta REST client + JSON-P. Jakarta EE has no standard OAuth2 client-credentials client, so the token exchange is small explicit code. |
| [`microprofile/`](microprofile/) | Eclipse MicroProfile 7.1 | Typed MicroProfile Rest Client for the token endpoint, MicroProfile Config, CDI, and a client request filter. MicroProfile has no OIDC client specification. |
| [`springboot/`](springboot/) | Spring Boot 4.2 | Spring Security OAuth2 client-credentials support with one small customization that adds the service-account username and app password to the token request. |
| [`aspnetcore/`](aspnetcore/) | C# / ASP.NET Core (.NET 8) | Typed `HttpClient` via `IHttpClientFactory`; explicit token exchange with cache and single 401 refresh. |
| [`nestjs/`](nestjs/) | TypeScript / NestJS (Node 20+) | Global `fetch` in an injectable service; the same service works in plain Node. |
| [`fastapi/`](fastapi/) | Python / FastAPI | One shared `httpx.AsyncClient`; the client module is framework-free (Django-portable). |
| [`go/`](go/) | Go 1.23 (standard library only) | One shared `http.Client`; no framework dependency. |
| [`laravel/`](laravel/) | PHP 8.2 / Laravel 11 | Laravel HTTP client + cache; drop into an existing Laravel application (Symfony shape noted). |
| [`ktor/`](ktor/) | Kotlin / Ktor (JDK 21) | Ktor CIO client; explicit token exchange with cache and single 401 refresh. |

## How Hayai machine authentication works

When your Hayai API key is created (in the operator console or the
customer portal), you receive three values:

| Value | What it is |
| --- | --- |
| Client id | OAuth2 client id of the Hayai machine provider. An identifier, not a secret. |
| Service-account username | Your per-tenant machine identity, e.g. `hayai-<tenant>-<instance>-<suffix>`. |
| App password | The secret, shown exactly once at creation. Store it in your secret store. |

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
Customers never receive one. The app password is your credential; it is
scoped to your tenant and to the operations your key was created for
(`hayai:detect`, `hayai:validate`, `hayai:parse`, `hayai:convert`), and
it can be rotated or revoked independently of every other customer.

The returned JWT is then sent as `Authorization: Bearer <jwt>` on Hayai
API calls, for example `GET https://app.hayai.ch/api/v1/documents/formats`
or `POST https://app.hayai.ch/api/v1/documents/convert?targetFormat=UBL_2_1`.
Every example caches the JWT and re-exchanges the app password before it
expires; there is no refresh token in this grant and never a token
request per document.

Request only the scopes your key is entitled to. Asking for more does
not grant more: entitlement comes from your key, and an operation your
key does not include is refused with `403`.

## Configuration shared by all examples

All examples read the same environment variables; no secret is ever
committed:

| Variable | Required | Meaning |
| --- | --- | --- |
| `HAYAI_CLIENT_ID` | yes | OAuth2 client id of the Hayai machine provider. |
| `HAYAI_SERVICE_ACCOUNT` | yes | Your per-tenant service-account username. |
| `HAYAI_APP_PASSWORD` | yes | The app password from API-key creation. Inject it from your secret store. |
| `HAYAI_API_URL` | no | Hayai API base URL (default `https://app.hayai.ch`). |
| `HAYAI_SCOPES` | no | Comma-separated operation scopes to request. |

Each example's README has its exact run instructions. In short:

```bash
export HAYAI_CLIENT_ID='<client id>'
export HAYAI_SERVICE_ACCOUNT='<service-account username>'
export HAYAI_APP_PASSWORD='<from your secret store>'
```

then start the example of your stack and call
`curl http://localhost:8080/example/formats` (the Jakarta EE and
MicroProfile examples run on Open Liberty, port 9080). Each example's
README lists its exact prerequisites and run/test commands; the
non-Java examples also demonstrate validate, parse, preflight and one
bounded batch conversion, and surface `422` diagnostics (including
`LOSS_*` warnings) unchanged.

## Security notes

- The demo `/example/*` endpoints intentionally have no authentication
  of their own. They are a local example, not a service to deploy as-is:
  anyone who can reach them can spend your Hayai quota.
- Hayai validation is strict by default. An invalid document, or a
  conversion that would lose information, is refused with `422` and
  explicit diagnostics instead of being silently degraded. The examples
  pass Hayai's status code and body through unchanged so those
  diagnostics reach your integration.
- Human users sign in at [app.hayai.ch](https://app.hayai.ch/)
  directly. Embedding Hayai calls *as the signed-in user* in your own
  web application would need a dedicated OIDC client registration with
  its own redirect URIs; do not reuse the machine client id in a
  browser.
