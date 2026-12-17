package ch.hayai.example

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * (OAuth2 client_credentials grant), cached until shortly before expiry
 * and refreshed once on 401. There is deliberately no provider client
 * secret and no raw X-Api-Key header; customers never receive one.
 */
class HayaiClient(
    private val settings: HayaiSettings,
    private val http: HttpClient = HttpClient(CIO) {
        expectSuccess = false
        engine { requestTimeout = 30_000 }
    },
) {
    private val tokenMutex = Mutex()
    private var token: String? = null
    private var tokenExpiresAtMillis: Long = 0

    private suspend fun accessToken(forceRefresh: Boolean): String = tokenMutex.withLock {
        // Re-exchanging the app password IS the refresh (this grant has
        // no refresh token).
        val cached = token
        if (!forceRefresh && cached != null &&
            System.currentTimeMillis() < tokenExpiresAtMillis - 30_000
        ) {
            return@withLock cached
        }
        val form = listOf(
            "grant_type" to "client_credentials",
            "client_id" to settings.clientId,
            "username" to settings.serviceAccount,
            "password" to settings.appPassword,
            "scope" to settings.scopes,
            // deliberately no client_secret
        ).joinToString("&") { (key, value) -> "$key=${value.encodeURLParameter()}" }
        val response = http.post(settings.tokenUrl) {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(form)
        }
        val body = response.bodyAsText()
        if (response.status != HttpStatusCode.OK) {
            throw HayaiException(response.status.value, body, null, null)
        }
        val payload = Json.parseToJsonElement(body).jsonObject
        val accessToken = payload.getValue("access_token").jsonPrimitive.content
        val expiresIn = payload["expires_in"]?.jsonPrimitive?.content?.toLongOrNull() ?: 300
        token = accessToken
        tokenExpiresAtMillis = System.currentTimeMillis() + expiresIn * 1000
        accessToken
    }

    private suspend fun request(
        path: String,
        jsonBody: String? = null,
        rawBody: ByteArray? = null,
        method: String = "POST",
    ): HayaiResponse {
        var response: HttpResponse? = null
        for (attempt in 0..1) {
            // Refresh once on 401, never loop.
            val bearer = accessToken(forceRefresh = attempt == 1)
            response = if (method == "GET") {
                http.get("${settings.apiUrl}$path") {
                    header(HttpHeaders.Authorization, "Bearer $bearer")
                }
            } else {
                http.post("${settings.apiUrl}$path") {
                    header(HttpHeaders.Authorization, "Bearer $bearer")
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
            if (response.status != HttpStatusCode.Unauthorized || attempt == 1) break
        }
        val upstream = response!!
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
