package ch.hayai.example

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.authProvider
import io.ktor.client.plugins.auth.providers.BearerAuthProvider
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.bearer
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Hayai machine-client configuration, from environment variables only.
 * The app password is a secret: inject it from your secret store,
 * never commit it.
 */
data class HayaiSettings(
    val clientId: String,
    val serviceAccount: String,
    val appPassword: String,
    val apiUrl: String = "https://app.hayai.ch",
    val tokenUrl: String = "https://auth.hayai.ch/application/o/token/",
    val scopes: String = "hayai:detect hayai:validate hayai:parse hayai:convert",
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): HayaiSettings {
            val required = listOf("HAYAI_CLIENT_ID", "HAYAI_SERVICE_ACCOUNT", "HAYAI_APP_PASSWORD")
            val missing = required.filter { env[it].isNullOrEmpty() }
            require(missing.isEmpty()) {
                // Fail closed at startup, not on the first document.
                "missing required environment variables: ${missing.joinToString(", ")}"
            }
            // HAYAI_SCOPES is comma-separated in the shared example
            // contract; the token endpoint wants space-separated scopes.
            val scopes = env["HAYAI_SCOPES"].orEmpty()
                .split(',', ' ').filter { it.isNotBlank() }.joinToString(" ")
            return HayaiSettings(
                clientId = env.getValue("HAYAI_CLIENT_ID"),
                serviceAccount = env.getValue("HAYAI_SERVICE_ACCOUNT"),
                appPassword = env.getValue("HAYAI_APP_PASSWORD"),
                apiUrl = (env["HAYAI_API_URL"] ?: "https://app.hayai.ch").trimEnd('/'),
                tokenUrl = env["HAYAI_TOKEN_URL"] ?: "https://auth.hayai.ch/application/o/token/",
                scopes = scopes.ifEmpty { "hayai:detect hayai:validate hayai:parse hayai:convert" },
            )
        }
    }
}

/**
 * A non-2xx Hayai response, surfaced unchanged. 401/403 =
 * authentication/scope, 413 = payload limits, 422 = strict validation
 * refused the document; [diagnostics] carries the structured entries
 * (including LOSS_* warnings) and must never be swallowed.
 */
class HayaiException(
    val status: Int,
    val body: String,
    val errorCode: String?,
    val diagnostics: JsonArray?,
) : RuntimeException("Hayai returned $status ($errorCode): ${body.take(500)}")

data class HayaiResponse(val status: Int, val body: String, val contentType: String?)

/**
 * Hayai machine client. Authentication: the per-tenant service-account
 * username and app password are exchanged for a short-lived Bearer JWT
 * (OAuth2 client_credentials grant). There is deliberately no provider
 * client secret and no raw X-Api-Key header; customers never receive one.
 *
 * Ktor has no client-credentials grant client, so the token exchange
 * itself stays explicit in [fetchAccessToken]. Everything after that is
 * the framework's job: the Ktor client Auth plugin's bearer provider
 * attaches the token, caches it between requests, and on a 401 calls
 * the refresh callback once and retries the request once. This grant
 * issues no refresh token, so "refresh" means re-exchanging the app
 * password; [BearerTokens.refreshToken] is therefore null.
 *
 * The [http] client passed in (CIO by default) is the token client: it
 * deliberately has no Auth plugin. The API client is derived from it
 * with `config {}` -- same engine and connection pool, separate plugin
 * pipeline -- and only the derived client installs Auth. Calling the
 * token endpoint through the Auth client from inside loadTokens /
 * refreshTokens would deadlock on the provider's token cache (and
 * recurse on a token-endpoint 401), so the callbacks always go through
 * the separate token client, never through `RefreshTokensParams.client`.
 */
class HayaiClient(
    private val settings: HayaiSettings,
    http: HttpClient = HttpClient(CIO) {
        expectSuccess = false
        engine { requestTimeout = 30_000 }
    },
) {
    private val tokenHttp: HttpClient = http

    // Only ever attach the token to the configured Hayai API origin,
    // never to some other host this client might be pointed at.
    private val apiOrigin = Url(settings.apiUrl)

    private val apiHttp: HttpClient = http.config {
        install(Auth) {
            bearer {
                loadTokens {
                    BearerTokens(accessToken = fetchAccessToken(), refreshToken = null)
                }
                refreshTokens {
                    // No refresh token exists for this grant:
                    // re-exchange the app password for a fresh JWT.
                    BearerTokens(accessToken = fetchAccessToken(), refreshToken = null)
                }
                sendWithoutRequest { request ->
                    // URLBuilder.port is 0 when no port was written in
                    // the URL, unlike Url.port which defaults it; compare
                    // effective ports so https://app.hayai.ch matches.
                    val requestPort = request.url.port.takeIf { it != 0 }
                        ?: request.url.protocol.defaultPort
                    request.url.protocol == apiOrigin.protocol &&
                        request.url.host == apiOrigin.host &&
                        requestPort == apiOrigin.port
                }
            }
        }
    }

    // BearerTokens carries no expiry, so the plugin cache alone would
    // keep sending an expired JWT until a 401 proves it. Remember
    // expires_in from the token response and clear the plugin's cache
    // shortly before expiry (see request()); the 401 refresh above
    // remains the fallback for revocation or clock skew.
    @Volatile
    private var tokenExpiresAtMillis: Long = 0

    private suspend fun fetchAccessToken(): String {
        val response = tokenHttp.submitForm(
            url = settings.tokenUrl,
            formParameters = Parameters.build {
                append("grant_type", "client_credentials")
                append("client_id", settings.clientId)
                append("username", settings.serviceAccount)
                append("password", settings.appPassword)
                append("scope", settings.scopes)
                // deliberately no client_secret
            },
        )
        val body = response.bodyAsText()
        if (response.status != HttpStatusCode.OK) {
            throw HayaiException(response.status.value, body, null, null)
        }
        val payload = Json.parseToJsonElement(body).jsonObject
        val accessToken = payload.getValue("access_token").jsonPrimitive.content
        val expiresIn = payload["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 300
        tokenExpiresAtMillis = System.currentTimeMillis() + expiresIn * 1000
        return accessToken
    }

    private suspend fun request(
        path: String,
        jsonBody: String? = null,
        rawBody: ByteArray? = null,
        method: String = "POST",
    ): HayaiResponse {
        if (tokenExpiresAtMillis != 0L &&
            System.currentTimeMillis() >= tokenExpiresAtMillis - 30_000
        ) {
            // Force loadTokens to re-exchange the app password instead
            // of sending a token that is about to expire. A concurrent
            // clear/refresh can at worst cause one extra token
            // exchange; the plugin serializes the actual load.
            apiHttp.authProvider<BearerAuthProvider>()?.clearToken()
        }
        // The Auth plugin attaches the Bearer token (sendWithoutRequest)
        // and, on 401, refreshes it once and retries once. A second 401
        // is returned here and surfaced as a HayaiException below.
        val upstream = if (method == "GET") {
            apiHttp.get("${settings.apiUrl}$path")
        } else {
            apiHttp.post("${settings.apiUrl}$path") {
                when {
                    jsonBody != null -> {
                        contentType(ContentType.Application.Json)
                        setBody(jsonBody)
                    }
                    rawBody != null -> {
                        contentType(ContentType.Application.OctetStream)
                        setBody(rawBody)
                    }
                }
            }
        }
        val body = upstream.bodyAsText()
        if (upstream.status.value >= 400) {
            var errorCode: String? = null
            var diagnostics: JsonArray? = null
            runCatching {
                val parsed = Json.parseToJsonElement(body).jsonObject
                errorCode = parsed["errorCode"]?.jsonPrimitive?.content
                diagnostics = parsed["diagnostics"]?.jsonArray
            } // non-JSON error body: surface it raw
            throw HayaiException(upstream.status.value, body, errorCode, diagnostics)
        }
        return HayaiResponse(
            upstream.status.value, body, upstream.headers[HttpHeaders.ContentType],
        )
    }

    suspend fun formats(): HayaiResponse =
        request("/api/v1/documents/formats", method = "GET")

    suspend fun detect(document: ByteArray): HayaiResponse =
        request("/api/v1/documents/detect", rawBody = document)

    suspend fun validate(document: ByteArray): HayaiResponse =
        request("/api/v1/documents/validate", rawBody = document)

    suspend fun parse(document: ByteArray): HayaiResponse =
        request("/api/v1/documents/parse", rawBody = document)

    /** Ask whether strict conversion would succeed, without converting. */
    suspend fun preflight(document: ByteArray, targetFormat: String): HayaiResponse =
        request(
            "/api/v1/documents/preflight",
            jsonBody = buildJsonObject {
                put("content", document.decodeToString())
                put("targetFormat", targetFormat)
            }.toString(),
        )

    /**
     * Detailed conversion: diagnostics/LOSS_* warnings stay visible.
     * Strict is the default; best-effort is an explicit opt-in and may
     * be refused with 403 by deployments that lock it.
     */
    suspend fun convertDetailed(
        document: ByteArray,
        targetFormat: String,
        failOnValidationError: Boolean = true,
    ): HayaiResponse = request(
        "/api/v1/documents/convert/detailed",
        jsonBody = buildJsonObject {
            put("content", document.decodeToString())
            put("targetFormat", targetFormat)
            put("failOnValidationError", failOnValidationError)
        }.toString(),
    )

    /** One bounded batch; each item reports its own outcome. */
    suspend fun convertBatch(
        documents: List<ByteArray>,
        targetFormat: String,
    ): HayaiResponse = request(
        "/api/v1/documents/convert/batch",
        jsonBody = buildJsonObject {
            putJsonArray("items") {
                documents.forEachIndexed { index, document ->
                    add(buildJsonObject {
                        put("clientReference", "item-${index + 1}")
                        put("content", document.decodeToString())
                        put("targetFormat", targetFormat)
                    })
                }
            }
        }.toString(),
    )
}
