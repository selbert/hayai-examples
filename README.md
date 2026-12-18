# Hayai examples

Sample machine clients for the [Hayai](https://hayai.ch/) document API,
one per stack. Each example is a small standalone application with
demo endpoints (`/example/formats`, `/example/detect`,
`/example/convert`, and in the newer examples also validate, parse,
preflight and batch) that proxy to Hayai, so you can try the
authenticated integration with curl and then copy the authentication
setup into your own application.

Examples are grouped first by programming language, then by framework:

| Language | Example | Stack | Authentication |
| --- | --- | --- | --- |
| Java | [`java/quarkus/`](java/quarkus/) | Quarkus 4 | Plain `quarkus-oidc-client` configuration plus `@OidcClientFilter`; no token-handling code. |
| Java | [`java/springboot/`](java/springboot/) | Spring Boot 4.2 | Spring Security OAuth2 client-credentials support with one small customization that adds the service-account username and app password to the token request. |
| Java | [`java/jakartaee/`](java/jakartaee/) | Pure Jakarta EE 11 | Spec-only CDI + Jakarta REST client + JSON-P. Jakarta EE has no standard OAuth2 client-credentials client, so the token exchange is small explicit code. |
| Java | [`java/microprofile/`](java/microprofile/) | Eclipse MicroProfile 7.1 | Typed MicroProfile Rest Client for the token endpoint, MicroProfile Config, CDI, and a client request filter. MicroProfile has no OIDC client specification. |
| Kotlin | [`kotlin/ktor/`](kotlin/ktor/) | Ktor (JDK 21) | Ktor client Auth bearer support for token attachment and 401 refresh; the client-credentials exchange itself is explicit because Ktor has no grant client. |
| C# | [`csharp/aspnetcore/`](csharp/aspnetcore/) | ASP.NET Core (.NET 8) | Duende.AccessTokenManagement token manager (no client secret, username/password parameters) with typed `HttpClient`; one explicit 401 refresh-and-retry remains because the automatic handler did not force renewal in testing. |
| TypeScript | [`typescript/nestjs/`](typescript/nestjs/) | NestJS (Node 20+, ESM) | `openid-client` v6 client-credentials grant with `None()` client authentication (no client secret, username/password parameters), manually configured from the token URL instead of discovery; injectable NestJS service keeps the token cache and one 401 retry. |
| Python | [`python/fastapi/`](python/fastapi/) | FastAPI | Authlib `AsyncOAuth2Client` over HTTPX; the client module remains framework-free (Django-portable). |
| Go | [`go/x-oauth2/`](go/x-oauth2/) | Go 1.23 | `golang.org/x/oauth2/clientcredentials` token source with the standard-library HTTP client. |
| PHP | [`php/laravel/`](php/laravel/) | Laravel 12 (PHP 8.2+) | League OAuth2 Client for the token grant, Laravel cache for the access token; drop into an existing Laravel application (Symfony shape noted). |

Quarkus is not the only stack that can do the whole machine-authentication
flow: Spring Security does it too, and the other ecosystems have mature
OAuth2/OIDC client libraries. The difference is how much is built into the
framework itself. Quarkus and Spring provide the client, token cache,
refresh/re-exchange and request attachment as framework facilities. NestJS,
FastAPI, Go and Laravel use their ecosystem OAuth2 client for the grant and
keep a small amount of application code for caching or 401 retry where the
library does not own that lifecycle. Jakarta EE and MicroProfile have no
standard outgoing OAuth2 client-credentials client, so those examples keep
the exchange explicit rather than pretending an incoming-login OIDC mechanism
or JWT verification library can obtain the token.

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
MicroProfile examples run on Open Liberty, port 9080; the Laravel
example's routes carry Laravel's `/api` prefix, so
`/api/example/formats`). Each example's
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
