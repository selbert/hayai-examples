# Hayai example client (Eclipse MicroProfile)

A minimal **pure Eclipse MicroProfile 7.1** application (WAR, Jakarta EE 10,
Java 25) that calls the [Hayai](https://hayai.ch/) document API as a machine
client, using only standard MicroProfile/Jakarta EE APIs: MicroProfile Rest
Client for the typed HTTP clients, MicroProfile Config for environment-driven
configuration, and CDI for wiring. The reference runtime is
[Open Liberty](https://openliberty.io/) with the `microProfile-7.1` and
`jakartaee-10.0` features (see
[`src/main/liberty/config/server.xml`](src/main/liberty/config/server.xml));
the WAR itself contains no Liberty-specific code and should run on any
MicroProfile 7.1 / Jakarta EE 10 runtime.

> **An honest note about authentication.** MicroProfile has **no OIDC client
> specification**: there is no standard MicroProfile API that acquires an
> access token for outgoing calls. (MicroProfile JWT Authentication is the
> opposite direction — it *verifies* incoming tokens on the server side.)
> So, unlike frameworks that ship an OIDC client, a pure MicroProfile
> application performs the token exchange itself. In this example that is
> deliberately small and still fully typed: a MicroProfile Rest Client
> interface for the token endpoint ([`TokenClient`](src/main/java/ch/hayai/example/TokenClient.java)),
> a CDI bean that caches the token until shortly before expiry
> ([`TokenProvider`](src/main/java/ch/hayai/example/TokenProvider.java)), and a
> `ClientRequestFilter` that attaches it as a Bearer header
> ([`BearerTokenFilter`](src/main/java/ch/hayai/example/BearerTokenFilter.java)).
> Everything else — configuration, the Hayai API client, the demo resource —
> is plain MicroProfile/Jakarta EE with no custom plumbing.

## How Hayai machine authentication works

When your Hayai API key is created (in the operator console or the customer
portal), you receive three values:

| Value | What it is |
| --- | --- |
| Client id | OAuth2 client id of the Hayai machine provider. An identifier, not a secret. |
| Service-account username | Your per-tenant machine identity, e.g. `hayai-<tenant>-<instance>-<suffix>`. |
| App password | The secret, shown exactly once at creation. Store it in your secret store. |

Your application exchanges the username and app password for a short-lived JWT
at the identity provider's token endpoint, using the OAuth2
`client_credentials` grant:

```http
POST https://auth.hayai.ch/application/o/token/
Content-Type: application/x-www-form-urlencoded

grant_type=client_credentials
&client_id=<client id>
&username=<service-account username>
&password=<app password>
&scope=hayai:detect hayai:validate hayai:parse hayai:convert
```

Note what is **not** in that request: a provider client secret. Customers
never receive one. The app password is your credential; it is scoped to your
tenant and to the operations your key was created for (`hayai:detect`,
`hayai:validate`, `hayai:parse`, `hayai:convert`), and it can be rotated or
revoked independently of every other customer.

The returned JWT is then sent as `Authorization: Bearer <jwt>` on Hayai API
calls, for example `GET https://app.hayai.ch/api/v1/documents/formats` or
`POST https://app.hayai.ch/api/v1/documents/convert?targetFormat=UBL_2_1`.

In this example:

- `TokenClient` is the typed Rest Client for the token endpoint above. Its
  configured base URL *is* the full token endpoint, which is why the
  interface carries no `@Path`.
- `TokenProvider` builds the form (username and app password, deliberately no
  `client_secret`), calls `TokenClient`, and caches the JWT. It exchanges the
  app password again only when the cached token is about to expire (30 seconds
  before, or half the lifetime for very short-lived tokens). There is no
  refresh token in this grant; re-exchanging *is* the refresh, and there is
  never a token request per document. A token response without a usable
  `access_token`/`expires_in` fails closed and caches nothing.
- `BearerTokenFilter` is registered on `HayaiClient` only (not on
  `TokenClient`) and puts the cached JWT into the `Authorization` header of
  every Hayai API request, replacing any header that was already there.

Request only the scopes your key is entitled to. Asking for more does not
grant more: entitlement comes from your key, and an operation your key does
not include is refused with `403`.

## Configuration

All configuration is environment-driven through MicroProfile Config.
[`META-INF/microprofile-config.properties`](src/main/resources/META-INF/microprofile-config.properties)
maps the environment variables onto config keys with MicroProfile Config
property expressions (`${HAYAI_CLIENT_ID}` etc.), and the standard
`<configKey>/mp-rest/url` keys set the two Rest Client base URLs.

| Variable | Required | Default | Purpose |
| --- | --- | --- | --- |
| `HAYAI_CLIENT_ID` | yes | — | OAuth2 client id from API-key creation. |
| `HAYAI_SERVICE_ACCOUNT` | yes | — | Service-account username from API-key creation. |
| `HAYAI_APP_PASSWORD` | yes | — | App password (the secret). Inject from your secret store. |
| `HAYAI_API_URL` | no | `https://app.hayai.ch` | Hayai API base URL (e.g. a customer-hosted deployment). |
| `HAYAI_TOKEN_URL` | no | `https://auth.hayai.ch/application/o/token/` | Full token endpoint URL. |
| `HAYAI_SCOPES` | no | all four operations | Space-separated scopes to request (commas are accepted and normalized). |

The three required variables have no default on purpose: if one is missing,
startup fails instead of the example running with a placeholder credential.

## Build and test

Prerequisites: JDK 25 and Maven 3.9+.

```bash
mvn test       # unit tests; no server and no network needed
mvn package    # WAR in target/hayai-example-microprofile.war
```

The tests cover token caching and refresh-before-expiry with a fake token
client and a fake clock, the exact token form contents (username and app
password present, `client_secret` absent), the Bearer filter replacing an
existing `Authorization` header, and JSON-B mapping of the token response.
They never talk to Hayai or the identity provider.

## Run the example (Open Liberty)

1. Build the WAR as above.
2. Install Open Liberty (the full runtime, or the kernel plus
   `bin/installUtility install microProfile-7.1 jakartaee-10.0`) and create a
   server:

   ```bash
   bin/server create hayai-example
   ```

3. Copy [`src/main/liberty/config/server.xml`](src/main/liberty/config/server.xml)
   to `usr/servers/hayai-example/server.xml` and the WAR to
   `usr/servers/hayai-example/apps/hayai-example-microprofile.war`.
4. Export the credentials and start the server (on JDK 25; the WAR is
   compiled to Java 25 bytecode — if your runtime runs an older JDK, lower
   `maven.compiler.release` in `pom.xml`, the code uses no Java 25 features):

   ```bash
   export HAYAI_CLIENT_ID='<client id from API-key creation>'
   export HAYAI_SERVICE_ACCOUNT='<service-account username>'
   export HAYAI_APP_PASSWORD='<app password from your secret store>'

   bin/server run hayai-example
   ```

5. In another terminal, call the demo endpoints (Liberty's default HTTP port
   is 9080, and `server.xml` sets the context root to `/`):

   ```bash
   # Which formats can Hayai detect, parse and convert?
   curl http://localhost:9080/example/formats

   # Detect the format of a document you received:
   curl -X POST --data-binary @invoice.xml http://localhost:9080/example/detect

   # Convert it to UBL 2.1:
   curl -X POST --data-binary @invoice.xml \
     'http://localhost:9080/example/convert?targetFormat=UBL_2_1'
   ```

The demo endpoints in
[`ExampleResource`](src/main/java/ch/hayai/example/ExampleResource.java)
proxy to Hayai through the authenticated Rest Client and pass Hayai's status
code, body and content type back unchanged. That pass-through is deliberate:
Hayai validation is strict and fail-closed, so an invalid document or a
conversion that would lose information comes back as `422` with explicit
diagnostics instead of a silently degraded result. Your integration should
branch on the status and surface those diagnostics, not flatten them into a
generic error.

One `server.xml` detail worth understanding: outbound HTTPS to
`auth.hayai.ch` and `app.hayai.ch` must trust the public CA certificates, so
the example sets `<ssl id="defaultSSLConfig" trustDefaultCerts="true"/>`,
which makes Liberty use the JDK's default truststore. For a production
deployment, configure an explicit truststore instead.

## Versions

| Piece | Version |
| --- | --- |
| Eclipse MicroProfile | 7.1 (`org.eclipse.microprofile:microprofile:7.1`, provided) |
| Jakarta EE | 10.0.0 (`jakarta.platform:jakarta.jakartaee-api`, provided) |
| Java | 25 |
| Open Liberty features | `microProfile-7.1`, `jakartaee-10.0` |
| Tests | JUnit 5.11.4, Yasson 3.0.3 (JSON-B/JSON-P, test scope only) |

MicroProfile 7.1 is aligned with Jakarta EE 10, which is why those two
feature/API versions pair up. If you move to a newer MicroProfile release
(such as 7.2), check which Jakarta EE version it aligns with and use the
matching Liberty feature names, rather than only bumping the version in
`pom.xml`.

## What about browser / user login?

This example is the machine-to-machine flow, which is how a billing platform
or a large company's backend integrates with Hayai. Human users do not need
an OIDC client of their own to use Hayai: they sign in to the Hayai web
application at [app.hayai.ch](https://app.hayai.ch/) directly, where the
browser authorization-code flow is already handled.

Embedding Hayai calls in your own web application *as the signed-in user*
would require a dedicated OIDC client registration for your application (its
own redirect URIs and consent), which is a different integration from the API
key above. If you need that, talk to us — do not reuse the machine client id
in a browser.

## Security notes

- The app password is a secret. Inject it from your secret store as an
  environment variable; never commit it, never paste it into a chat or a
  ticket, and rotate it immediately if it may have been exposed. Creating a
  second key, switching over, then revoking the old one gives you rotation
  without downtime.
- Revoking a key stops new JWTs immediately; JWTs already issued stay valid
  until their short expiry. Never log `Authorization` headers, token
  responses, or the app password.
- The demo endpoints have no authentication of their own. Run the example
  locally; do not deploy it as a public proxy holding your key.

## Layout

```text
pom.xml                                   WAR; MicroProfile 7.1 + Jakarta EE 10 APIs (provided)
src/main/java/ch/hayai/example/
  HayaiClient.java        typed Rest Client for the Hayai document API
  TokenClient.java        typed Rest Client for the token endpoint
  TokenProvider.java      app-password exchange + JWT cache (CDI, MP Config)
  BearerTokenFilter.java  attaches Authorization: Bearer <jwt>
  TokenResponse.java      JSON-B mapping of the token response
  ExampleResource.java    demo endpoints proxying to Hayai
  HayaiApplication.java   Jakarta REST application root (@ApplicationPath)
src/main/resources/META-INF/
  microprofile-config.properties  environment-variable mapping, Rest Client URLs
src/main/webapp/WEB-INF/beans.xml  CDI bean archive
src/main/liberty/config/server.xml Open Liberty server configuration
src/test/java/ch/hayai/example/    unit tests (no server, no network)
```
