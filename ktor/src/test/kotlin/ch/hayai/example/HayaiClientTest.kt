package ch.hayai.example

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Mock-HTTP tests: no live Hayai, no real credentials (placeholders). */
class HayaiClientTest {

    private val settings = HayaiSettings(
        clientId = "<client-id-placeholder>",
        serviceAccount = "<service-account-placeholder>",
        appPassword = "<app-password-placeholder>",
    )

    private fun clientWith(
        apiHandler: (HttpRequestData) -> Pair<HttpStatusCode, String>,
        tokenBodies: MutableList<String> = mutableListOf(),
        authorizationHeaders: MutableList<String?> = mutableListOf(),
    ): HayaiClient {
        val engine = MockEngine { request ->
            if (request.url.host == "auth.hayai.ch") {
                tokenBodies += (request.body as io.ktor.http.content.TextContent).text
                respond(
                    """{"access_token":"test-jwt","expires_in":300}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            } else {
                authorizationHeaders += request.headers[HttpHeaders.Authorization]
                val (status, body) = apiHandler(request)
                respond(
                    body, status,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
            }
        }
        return HayaiClient(settings, HttpClient(engine) { expectSuccess = false })
    }

    @Test
    fun tokenExchangeHasNoClientSecretAndBearerIsSent() = runBlocking {
        val tokenBodies = mutableListOf<String>()
        val authorizationHeaders = mutableListOf<String?>()
        val client = clientWith(
            { HttpStatusCode.OK to """[{"id":"UBL_2_1"}]""" },
            tokenBodies, authorizationHeaders,
        )
        client.formats()
        assertFalse(tokenBodies.single().contains("client_secret"))
        assertEquals("Bearer test-jwt", authorizationHeaders.single())
    }

    @Test
    fun unauthorizedRefreshesTokenExactlyOnce() = runBlocking {
        var apiCalls = 0
        val tokenBodies = mutableListOf<String>()
        val client = clientWith(
            {
                apiCalls++
                if (apiCalls == 1) HttpStatusCode.Unauthorized to "{}"
                else HttpStatusCode.OK to "{}"
            },
            tokenBodies,
        )
        client.detect("<Invoice/>".encodeToByteArray())
        assertEquals(2, apiCalls)
        assertEquals(2, tokenBodies.size)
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
}
