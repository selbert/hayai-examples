# Hayai example client — Quarkus

A minimal [Quarkus 4](https://quarkus.io/) application that calls the
[Hayai](https://hayai.ch/) document API as a machine client, using
**plain Quarkus OIDC client support** — the standard
`quarkus-oidc-client` extension plus its REST client filter. There is no
Hayai-specific authentication code in this example, and no custom
token handling: the whole integration is configuration in
[`application.properties`](src/main/resources/application.properties) and
one annotation on the REST client interface.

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

Quarkus does all of this for you:

- `quarkus-oidc-client` discovers the token endpoint from the issuer
  (`https://auth.hayai.ch/application/o/hayai-api/`), performs the grant
  above, caches the JWT, and re-exchanges the app password before it
  expires. There is no refresh token in this grant; re-exchanging *is*
  the refresh, and there is never a token request per document.
- `@OidcClientFilter` on [`HayaiClient`](src/main/java/ch/hayai/example/HayaiClient.java)
  attaches the cached JWT to every REST client request.

The one configuration detail worth understanding is how the username and
app password reach the token request. Quarkus' `client` grant normally
authenticates with a client secret; Hayai instead identifies the caller
by username and app password, so they are passed as grant options and
the secret is deliberately absent:

```properties
quarkus.oidc-client.auth-server-url=https://auth.hayai.ch/application/o/hayai-api/
quarkus.oidc-client.client-id=${HAYAI_CLIENT_ID}
quarkus.oidc-client.grant.type=client
quarkus.oidc-client.grant-options.client.username=${HAYAI_SERVICE_ACCOUNT}
quarkus.oidc-client.grant-options.client.password=${HAYAI_APP_PASSWORD}
quarkus.oidc-client.scopes=hayai:detect,hayai:validate,hayai:parse,hayai:convert
# deliberately no quarkus.oidc-client.credentials.secret
```

Request only the scopes your key is entitled to. Asking for more does
not grant more: entitlement comes from your key, and an operation your
key does not include is refused with `403`.

## Run the example

Prerequisites: JDK 25 and Maven 3.9+.

```bash
export HAYAI_CLIENT_ID='<client id from API-key creation>'
export HAYAI_SERVICE_ACCOUNT='<service-account username>'
export HAYAI_APP_PASSWORD='<app password from your secret store>'

mvn quarkus:dev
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
[`ExampleResource`](src/main/java/ch/hayai/example/ExampleResource.java)
proxy to Hayai through the authenticated REST client and pass Hayai's
status code, body and diagnostics back unchanged. That pass-through is
deliberate: Hayai validation is strict and fail-closed, so an invalid
document or a conversion that would lose information comes back as
`422` with explicit diagnostics instead of a silently degraded result.
Your integration should branch on the status and surface those
diagnostics, not flatten them into a generic error.

Optional environment variables:

| Variable | Default | Purpose |
| --- | --- | --- |
| `HAYAI_API_URL` | `https://app.hayai.ch` | Hayai API base URL (e.g. a customer-hosted deployment). |
| `HAYAI_AUTH_SERVER_URL` | `https://auth.hayai.ch/application/o/hayai-api/` | Machine issuer of the identity provider. |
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
integration from the API key above. If you need that, talk to us —
do not reuse the machine client id in a browser.

## Security notes

- The app password is a secret. Inject it from your secret store as an
  environment variable; never commit it, never paste it into a chat or
  a ticket, and rotate it immediately if it may have been exposed.
  Creating a second key, switching over, then revoking the old one
  gives you rotation without downtime.
- Revoking a key stops new JWTs immediately; JWTs already issued stay
  valid until their short expiry. Never log `Authorization` headers or
  token responses.
- The demo endpoints have no authentication of their own. Run the
  example locally; do not deploy it as a public proxy holding your key.

## Build and test

```bash
mvn test       # unit tests; the Hayai client is mocked, no network needed
mvn package    # runnable jar in target/quarkus-app/
java -jar target/quarkus-app/quarkus-run.jar
```

## Layout

```text
src/main/java/ch/hayai/example/
  HayaiClient.java      typed REST client; @OidcClientFilter does the auth
  ExampleResource.java  demo endpoints proxying to Hayai
src/main/resources/
  application.properties  all OIDC client configuration, env-driven
```
