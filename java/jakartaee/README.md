# Hayai example — pure Jakarta EE 11

Calls the [Hayai](https://hayai.ch) e-invoice API from a plain Jakarta EE 11
WAR: **CDI + Jakarta REST client + JSON-P, and nothing else.** No MicroProfile,
no Quarkus, no Spring. The only compile-scope dependency is
`jakarta.platform:jakarta.jakartaee-api:11.0.0` in `provided` scope — the
application server supplies every implementation at runtime, so the WAR
contains no third-party libraries at all.

> **Honest framing up front:** Jakarta EE has no standard OAuth2
> client-credentials client. Jakarta Security's OpenID Connect support is for
> browser login of human users (redirects, authorization codes, sessions) —
> it does not cover machine-to-machine calls. So the token exchange in this
> example is a small amount of hand-written, spec-only code
> (`AccessTokenProvider` + `RestTokenFetcher`, ~150 lines including comments):
> build a form, POST it with the Jakarta REST client, parse the JSON with
> JSON-P, cache the token until shortly before it expires. That is the whole
> "OAuth2 client". Everything else is ordinary CDI and Jakarta REST.

## How Hayai machine auth works

Your application holds three things, issued for your tenant:

- a **client ID**,
- a **service account** name,
- that service account's **app password**.

There is deliberately **no provider client secret** — you never receive one,
and this example never sends one (a test asserts the form has no
`client_secret` parameter).

To call the API, the application first exchanges those credentials for a
short-lived bearer token:

```http
POST https://auth.hayai.ch/application/o/token/
Content-Type: application/x-www-form-urlencoded

grant_type=client_credentials
&client_id=<your client id>
&username=<your service account>
&password=<your app password>
&scope=hayai:detect hayai:validate hayai:parse hayai:convert
```

The response is JSON with `access_token` and `expires_in`. The token is then
sent as `Authorization: Bearer <token>` on API calls to
`https://app.hayai.ch`. `AccessTokenProvider` caches it and only fetches a new
one when the cached token is within 30 seconds of expiring, so in practice the
token endpoint is called rarely.

## What the example does

`ExampleResource` exposes three demo endpoints that proxy to Hayai, so you can
try the integration with curl. Responses are **pass-through**: Hayai's status,
content type and body are returned unchanged — including `422` validation
diagnostics when a document does not convert, which is exactly the information
you need to show your users or log.

| Demo endpoint | Hayai endpoint |
|---|---|
| `GET /example/formats` | `GET /api/v1/documents/formats` |
| `POST /example/detect` (raw document bytes) | `POST /api/v1/documents/detect` |
| `POST /example/convert?targetFormat=UBL_2_1` (raw document bytes) | `POST /api/v1/documents/convert?targetFormat=UBL_2_1` |

In your own application you would normally call `HayaiClient` from your
business code instead of exposing proxy endpoints. Note the demo endpoints are
unauthenticated — anyone who can reach them can spend your Hayai quota — so do
not deploy this WAR publicly as-is.

### Code layout

All in `src/main/java/ch/hayai/example/jakartaee/`:

- `HayaiConfig` — configuration from environment variables. (Jakarta EE has no
  standard config API; that is MicroProfile Config, which this example avoids
  on purpose.)
- `AccessTokenProvider` — builds the token form, caches the token, refreshes
  shortly before expiry. Thread-safe.
- `TokenFetcher` / `RestTokenFetcher` — the actual token-endpoint call
  (Jakarta REST client + JSON-P), behind a functional-interface seam so tests
  need no network.
- `HayaiClient` — the three Hayai calls, attaching the bearer token.
- `HayaiUpstream` / `RestHayaiUpstream` — the actual API call, returning raw
  status/content-type/bytes so nothing is lost in translation; also a seam for
  tests.
- `ExampleResource` — the demo JAX-RS resource.
- `HayaiExampleApplication` — `@ApplicationPath("/")` bootstrap; no `web.xml`.

`src/main/webapp/WEB-INF/beans.xml` enables CDI.
`src/main/liberty/config/server.xml` is the Open Liberty server configuration
(`jakartaee-11.0` feature).

## Configuration

Set these environment variables in the environment of the **server process**
(they are read with `System.getenv()`):

| Variable | Required | Default |
|---|---|---|
| `HAYAI_CLIENT_ID` | yes | — |
| `HAYAI_SERVICE_ACCOUNT` | yes | — |
| `HAYAI_APP_PASSWORD` | yes | — |
| `HAYAI_API_URL` | no | `https://app.hayai.ch` |
| `HAYAI_TOKEN_URL` | no | `https://auth.hayai.ch/application/o/token/` |
| `HAYAI_SCOPES` | no | `hayai:detect hayai:validate hayai:parse hayai:convert` |

Keep the app password in your secret store / environment, never in source
control or in `server.xml`. If a required variable is missing, the application
fails fast at startup naming the missing variable.

## Build and test

Requires JDK 25 and Maven 3.9+.

```bash
mvn test     # unit tests: no server, no network
mvn package  # produces target/hayai-example-jakartaee.war
```

The tests cover the token form parameters (including the absence of
`client_secret`), token caching and refresh timing, token-response parsing,
configuration defaults, and status/body pass-through of a `422` response. They
run without a server, which is why JUnit, a JSON-P implementation (Parsson)
and a Jakarta REST runtime delegate (RESTEasy core) appear in **test scope
only** — none of them ends up in the WAR.

## Run on Open Liberty (dev mode)

The POM declares the Liberty Maven plugin
(`io.openliberty.tools:liberty-maven-plugin`, pinned Open Liberty kernel), so:

```bash
export HAYAI_CLIENT_ID=<your client id>
export HAYAI_SERVICE_ACCOUNT=<your service account>
export HAYAI_APP_PASSWORD=<your app password>
mvn liberty:dev
```

This downloads Open Liberty, installs the `jakartaee-11.0` feature from
`src/main/liberty/config/server.xml`, deploys the WAR at context root `/` on
port 9080, and reloads on code changes. Stop it with Ctrl+C. (First run
downloads the runtime and features, so it takes a while.)

Then:

```bash
curl http://localhost:9080/example/formats

curl -X POST --data-binary @invoice.xml \
     -H 'Content-Type: application/xml' \
     http://localhost:9080/example/detect

curl -X POST --data-binary @invoice.xml \
     -H 'Content-Type: application/xml' \
     'http://localhost:9080/example/convert?targetFormat=UBL_2_1'
```

## Run on any Jakarta EE 11 server

`mvn package` produces a plain WAR with no server-specific code. Deploy
`target/hayai-example-jakartaee.war` to Open Liberty, WildFly, GlassFish or
any other Jakarta EE 11 server, with the environment variables above set for
the server process. Two things to be aware of:

- **Context root:** the bundled Liberty `server.xml` sets context root `/`, so
  the URLs above work as shown. Other servers typically default to the WAR
  name, giving `http://localhost:8080/hayai-example-jakartaee/example/formats`
  unless you configure the context root yourself.
- **Java version:** this example is compiled for Java 25, so the server must
  run on JDK 25 (Jakarta EE 11 itself only requires Java 17; if your server is
  on an older JDK, lower `maven.compiler.release` in the POM — the code uses
  no Java 25-specific features).

For a manual Open Liberty deployment, copy the WAR into the server's `apps/`
directory and use the bundled `server.xml` (it already declares the
`webApplication` element with location `hayai-example-jakartaee.war`).

## Production notes

- `RestTokenFetcher` and `RestHayaiUpstream` create a fresh Jakarta REST
  `Client` per call. That is simple and correct; a busy production client
  would keep one `Client` for the application's lifetime instead.
- Only request the scopes you need (`HAYAI_SCOPES`): a detect-only integration
  should not hold convert permission.
- A `401` from the API usually means the token expired or was revoked; a `403`
  means the token lacks the scope for that operation; a `422` carries
  validation diagnostics in the body — surface them, don't swallow them.
