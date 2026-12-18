package ch.hayai.example

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Mock-HTTP tests: no live Hayai, no real credentials (placeholders). */
class HayaiClientTest {

    private val settings = HayaiSettings(
        clientId = "<client-id-placeholder>",
        serviceAccount = "<service-account-placeholder>",
        appPassword = "<app-password-placeholder>",
    )

    // The exact wire form of the hybrid grant: client_credentials plus
    // the service-account username/app password, space-separated scopes
    // (form-encoded as '+'), and no client_secret anywhere.
    private val expectedTokenForm =
        "grant_type=client_credentials" +
            "&client_id=%3Cclient-id-placeholder%3E" +
            "&username=%3Cservice-account-placeholder%3E" +
            "&password=%3Capp-password-placeholder%3E" +
            "&scope=hayai%3Adetect+hayai%3Avalidate+hayai%3Aparse+hayai%3Aconvert"

    private class Recorder {
        val tokenBodies = mutableListOf<String>()
        val tokenUrls = mutableListOf<String>()
        val tokenMethods = mutableListOf<HttpMethod>()
        val tokenContentTypes = mutableListOf<String?>()
        val tokenAuthorizationHeaders = mutableListOf<String?>()
        val apiAuthorizationHeaders = mutableListOf<String?>()
    }

    /**
     * [tokenHandler] receives the 1-based token-call number and returns
     * status to body; by default each exchange issues a fresh token
     * (test-jwt-1, test-jwt-2, ...) valid for 300 seconds, so tests can
     * tell cache reuse apart from a re-exchange.
     */
    private fun clientWith(
        apiHandler: (HttpRequestData) -> Pair<HttpStatusCode, String>,
        recorder: Recorder = Recorder(),
        tokenHandler: (Int) -> Pair<HttpStatusCode, String> = { call ->
            HttpStatusCode.OK to """{"access_token":"test-jwt-$call","expires_in":300}"""
        },
    ): HayaiClient {
        val engine = MockEngine { request ->
            if (request.url.host == "auth.hayai.ch") {
                recorder.tokenUrls += request.url.toString()
                recorder.tokenMethods += request.method
                recorder.tokenContentTypes += request.body.contentType?.toString()
                recorder.tokenAuthorizationHeaders += request.headers[HttpHeaders.Authorization]
                recorder.tokenBodies += when (val body = request.body) {
                    is TextContent -> body.text
                    is OutgoingContent.ByteArrayContent -> body.bytes().decodeToString()
                    else -> error("unexpected token request body: $body")
                }
                val (status, body) = tokenHandler(recorder.tokenBodies.size)
                respond(
                    body, status,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                recorder.apiAuthorizationHeaders += request.headers[HttpHeaders.Authorization]
                val (status, body) = apiHandler(request)
                respond(
                    body, status,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }
        // The injected client is the token client (no Auth plugin);
        // HayaiClient derives the Auth-bearing API client from it, so
        // these tests exercise the real plugin wiring over one engine.
        return HayaiClient(settings, HttpClient(engine) { expectSuccess = false })
    }

    @Test
    fun exactTokenFormNoClientSecretAndBearerSentImmediately() = runBlocking {
        val recorder = Recorder()
        val client = clientWith(
            { HttpStatusCode.OK to """[{"id":"UBL_2_1"}]""" },
            recorder,
        )
        client.formats()
        assertEquals(listOf(expectedTokenForm), recorder.tokenBodies)
        assertFalse(recorder.tokenBodies.single().contains("client_secret"))
        assertEquals(listOf("https://auth.hayai.ch/application/o/token/"), recorder.tokenUrls)
        assertEquals(listOf(HttpMethod.Post), recorder.tokenMethods)
        assertTrue(
            recorder.tokenContentTypes.single()
                ?.startsWith(ContentType.Application.FormUrlEncoded.toString()) == true,
        )
        // Separate token client: no Bearer token is attached to the
        // token exchange itself.
        assertNull(recorder.tokenAuthorizationHeaders.single())
        // sendWithoutRequest: the very first API request already carries
        // the token; there is no unauthenticated first attempt.
        assertEquals(listOf<String?>("Bearer test-jwt-1"), recorder.apiAuthorizationHeaders)
    }

    @Test
    fun pluginCachesTokenBetweenRequests() = runBlocking {
        val recorder = Recorder()
        val client = clientWith({ HttpStatusCode.OK to "{}" }, recorder)
        client.formats()
        client.formats()
        assertEquals(1, recorder.tokenBodies.size)
        assertEquals(
            listOf<String?>("Bearer test-jwt-1", "Bearer test-jwt-1"),
            recorder.apiAuthorizationHeaders,
        )
    }

    @Test
    fun tokenNearExpiryIsReExchangedBeforeNextRequest() = runBlocking {
        val recorder = Recorder()
        val client = clientWith(
            { HttpStatusCode.OK to "{}" },
            recorder,
            tokenHandler = { call ->
                // First token is already inside the 30 s safety margin.
                val expiresIn = if (call == 1) 10 else 300
                HttpStatusCode.OK to
                    """{"access_token":"test-jwt-$call","expires_in":$expiresIn}"""
            },
        )
        client.formats()
        client.formats()
        // Re-exchanged proactively: two token calls, no API 401 needed.
        assertEquals(2, recorder.tokenBodies.size)
        assertEquals(
            listOf<String?>("Bearer test-jwt-1", "Bearer test-jwt-2"),
            recorder.apiAuthorizationHeaders,
        )
    }

    @Test
    fun unauthorizedRefreshesTokenExactlyOnceAndRetriesWithNewToken() = runBlocking {
        var apiCalls = 0
        val recorder = Recorder()
        val client = clientWith(
            {
                apiCalls++
                // Deliberately no WWW-Authenticate header: with a single
                // bearer provider the plugin must still refresh on 401.
                if (apiCalls == 1) HttpStatusCode.Unauthorized to "{}"
                else HttpStatusCode.OK to "{}"
            },
            recorder,
        )
        client.detect("<Invoice/>".encodeToByteArray())
        assertEquals(2, apiCalls)
        assertEquals(listOf(expectedTokenForm, expectedTokenForm), recorder.tokenBodies)
        assertEquals(
            listOf<String?>("Bearer test-jwt-1", "Bearer test-jwt-2"),
            recorder.apiAuthorizationHeaders,
        )
    }

    @Test
    fun secondUnauthorizedSurfacesAndDoesNotLoop() = runBlocking {
        var apiCalls = 0
        val recorder = Recorder()
        val client = clientWith(
            {
                apiCalls++
                HttpStatusCode.Unauthorized to """{"errorCode":"UNAUTHORIZED"}"""
            },
            recorder,
        )
        val exception = assertFailsWith<HayaiException> { client.formats() }
        assertEquals(401, exception.status)
        assertEquals("UNAUTHORIZED", exception.errorCode)
        assertEquals(2, apiCalls)
        assertEquals(2, recorder.tokenBodies.size)
    }

    @Test
    fun tokenEndpointFailureSurfacesAndApiIsNotCalled() = runBlocking {
        val recorder = Recorder()
        val client = clientWith(
            { HttpStatusCode.OK to "{}" },
            recorder,
            tokenHandler = { HttpStatusCode.BadRequest to """{"error":"invalid_grant"}""" },
        )
        val exception = assertFailsWith<HayaiException> { client.formats() }
        assertEquals(400, exception.status)
        assertTrue(exception.body.contains("invalid_grant"))
        assertTrue(recorder.apiAuthorizationHeaders.isEmpty())
    }

    @Test
    fun refreshExchangeFailureSurfacesAndDoesNotRetry() = runBlocking {
        var apiCalls = 0
        val recorder = Recorder()
        val client = clientWith(
            {
                apiCalls++
                HttpStatusCode.Unauthorized to "{}"
            },
            recorder,
            tokenHandler = { call ->
                if (call == 1) {
                    HttpStatusCode.OK to """{"access_token":"test-jwt-1","expires_in":300}"""
                } else {
                    HttpStatusCode.BadRequest to """{"error":"invalid_grant"}"""
                }
            },
        )
        val exception = assertFailsWith<HayaiException> { client.formats() }
        // The re-exchange failure itself, not the original API 401,
        // and the API call is not retried with a stale token.
        assertEquals(400, exception.status)
        assertTrue(exception.body.contains("invalid_grant"))
        assertEquals(1, apiCalls)
        assertEquals(2, recorder.tokenBodies.size)
    }

    @Test
    fun unprocessableEntityDiagnosticsSurface() = runBlocking {
        val client = clientWith({
            HttpStatusCode.UnprocessableEntity to
                """{"status":422,"errorCode":"VALIDATION_FAILED","message":"refused",""" +
                """"diagnostics":[{"code":"LOSS_ATTACHMENT","severity":"ERROR"}]}"""
        })
        val exception = assertFailsWith<HayaiException> {
            client.convertDetailed("<Invoice/>".encodeToByteArray(), "UBL_2_1")
        }
        assertEquals(422, exception.status)
        assertTrue(exception.diagnostics.toString().contains("LOSS_ATTACHMENT"))
    }

    @Test
    fun settingsFromEnvConvertScopesAndFailClosedOnMissing() {
        val fromEnv = HayaiSettings.fromEnv(
            mapOf(
                "HAYAI_CLIENT_ID" to "<client-id-placeholder>",
                "HAYAI_SERVICE_ACCOUNT" to "<service-account-placeholder>",
                "HAYAI_APP_PASSWORD" to "<app-password-placeholder>",
                "HAYAI_SCOPES" to "hayai:detect,hayai:convert",
            ),
        )
        assertEquals("hayai:detect hayai:convert", fromEnv.scopes)
        assertEquals("https://app.hayai.ch", fromEnv.apiUrl)
        assertEquals("https://auth.hayai.ch/application/o/token/", fromEnv.tokenUrl)
        assertFailsWith<IllegalArgumentException> { HayaiSettings.fromEnv(emptyMap()) }
    }
}
