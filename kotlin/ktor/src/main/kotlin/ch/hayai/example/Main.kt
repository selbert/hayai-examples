package ch.hayai.example

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.receive
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing

/**
 * Demo endpoints proxying to Hayai. No auth of their own: local example
 * only, anyone who can reach them can spend your Hayai quota. Status,
 * body and diagnostics pass through unchanged: a 422 is information,
 * not a generic failure.
 */
fun main() {
    val hayai = HayaiClient(HayaiSettings.fromEnv())
    embeddedServer(Netty, port = 8080) {
        routing {
            suspend fun io.ktor.server.application.ApplicationCall.proxy(
                call: suspend () -> HayaiResponse,
            ) {
                try {
                    val upstream = call()
                    respondText(
                        upstream.body,
                        upstream.contentType?.let { ContentType.parse(it) }
                            ?: ContentType.Application.Json,
                        HttpStatusCode.fromValue(upstream.status),
                    )
                } catch (e: HayaiException) {
                    respondText(
                        e.body, ContentType.Application.Json,
                        HttpStatusCode.fromValue(e.status),
                    )
                }
            }
            get("/example/formats") { call.proxy { hayai.formats() } }
            post("/example/detect") {
                val body = call.receive<ByteArray>()
                call.proxy { hayai.detect(body) }
            }
            post("/example/validate") {
                val body = call.receive<ByteArray>()
                call.proxy { hayai.validate(body) }
            }
            post("/example/parse") {
                val body = call.receive<ByteArray>()
                call.proxy { hayai.parse(body) }
            }
            post("/example/preflight") {
                val body = call.receive<ByteArray>()
                val target = call.request.queryParameters["targetFormat"].orEmpty()
                call.proxy { hayai.preflight(body, target) }
            }
            post("/example/convert") {
                val body = call.receive<ByteArray>()
                val target = call.request.queryParameters["targetFormat"].orEmpty()
                val strictParam = call.request.queryParameters["failOnValidationError"]
                if (strictParam != null && strictParam != "true" && strictParam != "false") {
                    call.respondText(
                        """{"errorCode":"BAD_REQUEST","message":"failOnValidationError must be true or false"}""",
                        ContentType.Application.Json, HttpStatusCode.BadRequest,
                    )
                    return@post
                }
                call.proxy { hayai.convertDetailed(body, target, strictParam != "false") }
            }
        }
    }.start(wait = true)
}
