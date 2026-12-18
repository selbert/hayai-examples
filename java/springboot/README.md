# Hayai example client (Spring Boot)

A minimal [Spring Boot 4](https://spring.io/projects/spring-boot)
application that calls the [Hayai](https://hayai.ch/) document API as a
machine client, using **Spring Security's OAuth2 client support** — the
standard `spring-boot-starter-oauth2-client` plus Spring's
`OAuth2ClientHttpRequestInterceptor` on a `RestClient`. There is no
Hayai-specific authentication framework here and no hand-rolled token
handling: Spring acquires the JWT, caches it, renews it before expiry,
and attaches it to every API call. The single customization, explained
below, is two extra form parameters on the token request.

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

Spring Security does all of this for you, once the beans in
[`HayaiOAuth2Config`](src/main/java/ch/hayai/example/springboot/HayaiOAuth2Config.java)
are in place:

- `OAuth2ClientHttpRequestInterceptor` sits on the `RestClient` used for
  Hayai calls and asks the `OAuth2AuthorizedClientManager` for a token
  before each request.
- The manager returns the cached JWT while it is still valid — there is
  no token request per document — and only re-exchanges the app password
  when the JWT is about to expire. There is no refresh token in this
  grant; re-exchanging *is* the refresh.
- The manager is the `AuthorizedClientService` variant, so none of this
  needs a servlet request or a signed-in user: the "principal" is simply
  your application, which is exactly right for backend-to-backend calls.

## The one customization

A textbook `client_credentials` grant authenticates the client itself,
usually with a client secret (HTTP Basic or a `client_secret` form
parameter). Hayai has no client secret for you to hold, so this example
differs from a plain Spring setup in exactly one place:

1. The `ClientRegistration` is built in code with
   `ClientAuthenticationMethod.NONE` and no secret. That tells Spring to
   send neither a `client_secret` parameter nor an HTTP Basic
   `Authorization` header to the token endpoint. (Spring still puts
   `client_id` in the form body — it only omits it for HTTP Basic, where
   the id travels in the header instead — so you must not add it a second
   time.)
2. [`HayaiTokenParametersConverter`](src/main/java/ch/hayai/example/springboot/HayaiTokenParametersConverter.java)
   adds the two parameters that identify you instead: `username` (your
   service account) and `password` (your app password). It is registered
   with `addParametersConverter(...)` on Spring's
   `RestClientClientCredentialsTokenResponseClient`, alongside Spring's
   default converter that supplies `grant_type`, `client_id` and `scope`.

That is also why this example does not use
`spring.security.oauth2.client.*` properties: Boot's property-driven
registration expects a client secret for this grant. Building the
registration in code keeps the "there is no secret" choice explicit and
impossible to configure away by accident.

Request only the scopes your key is entitled to. Asking for more does
not grant more: entitlement comes from your key, and an operation your
key does not include is refused with `403`.

> Spring Security 6 note: the token client class was called
> `DefaultClientCredentialsTokenResponseClient`, and the parameters
> converter was attached to a separate
> `OAuth2ClientCredentialsGrantRequestEntityConverter`. Security 7
> (Spring Boot 4) renamed the client to
> `RestClientClientCredentialsTokenResponseClient` and moved
> `addParametersConverter` onto it. The token request on the wire is
> identical.

## Run the example

Prerequisites: JDK 25 and Maven 3.9+.

```bash
export HAYAI_CLIENT_ID='<client id from API-key creation>'
export HAYAI_SERVICE_ACCOUNT='<service-account username>'
export HAYAI_APP_PASSWORD='<app password from API-key creation>'

mvn spring-boot:run
```

Then, in another terminal:

```bash
# Which formats can Hayai detect, parse and convert?
curl http://localhost:8080/example/formats

# Detect the format of a document you received:
curl -X POST --data-binary @invoice.xml http://localhost:8080/example/detect

# Convert it to UBL 2.1:
curl -X POST --data-binary @invoice.xml \
  'http://localhost:8080/example/convert?targetFormat=UBL_2_1'
```

The demo endpoints in
[`ExampleController`](src/main/java/ch/hayai/example/springboot/ExampleController.java)
proxy to Hayai through the authenticated `RestClient` and pass Hayai's
status code, body and content type back unchanged. That pass-through is
deliberate: Hayai validation is strict and fail-closed, so an invalid
document or a conversion that would lose information comes back as
`422` with explicit diagnostics instead of a silently degraded result.
Your integration should branch on the status and surface those
diagnostics, not flatten them into a generic error.

Optional environment variables:

| Variable | Default | Purpose |
| --- | --- | --- |
| `HAYAI_API_URL` | `https://app.hayai.ch` | Hayai API base URL (e.g. a customer-hosted deployment). |
| `HAYAI_TOKEN_URL` | `https://auth.hayai.ch/application/o/token/` | Token endpoint of the identity provider. |
| `HAYAI_SCOPES` | all four operations | Comma-separated scopes to request. |

## What about browser / user login?

This example is the machine-to-machine flow, which is how a billing
platform or a large company's backend integrates with Hayai. Human users
do not need an OIDC client of their own to use Hayai: they sign in to
the Hayai web application at [app.hayai.ch](https://app.hayai.ch/)
directly, where the browser authorization-code flow is already handled.

Embedding Hayai calls in your own web application *as the signed-in
user* would require a dedicated OIDC client registration for your
application (its own redirect URIs and consent), which is a different
integration from the API key above. If you need that, talk to us — do
not reuse the machine client id in a browser.

## Security notes

- The app password is a secret. Inject it from your secret store as an
  environment variable; never commit it, never paste it into a chat or
  a ticket, and rotate it immediately if it may have been exposed.
  Creating a second key, switching over, then revoking the old one
  gives you rotation without downtime.
- Revoking a key stops new JWTs immediately; JWTs already issued stay
  valid until their short expiry. Never log `Authorization` headers or
  token responses.
- The demo endpoints have no authentication of their own (see the
  `SecurityFilterChain` bean in `HayaiOAuth2Config`, which exists only
  so the demo is reachable locally). Run the example locally; do not
  deploy it as a public proxy holding your key. In your own application,
  keep your normal security rules — outbound Hayai authentication is
  independent of how your users authenticate to you.

## Build and test

```bash
mvn test       # unit tests; no network and no server needed
mvn package    # runnable jar in target/
java -jar target/hayai-example-springboot-1.0.0-SNAPSHOT.jar
```

The tests pin down the token-request form (grant type, client id,
username, password, scopes — and the absence of any client secret),
verify that Hayai responses including `422` diagnostics pass through
unchanged, and load the full application context with placeholder
credentials to prove the OAuth2 wiring assembles.

## Layout

```text
src/main/java/ch/hayai/example/springboot/
  HayaiExampleApplication.java      entry point
  HayaiProperties.java              env-driven settings (no secrets in code)
  HayaiOAuth2Config.java            Spring Security OAuth2 client wiring
  HayaiTokenParametersConverter.java  the one customization: username/password
  HayaiDocumentClient.java          Hayai API calls, raw pass-through
  ExampleController.java            demo endpoints proxying to Hayai
src/main/resources/
  application.yml                   configuration, all env-driven
```
