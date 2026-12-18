package ch.hayai.example.jakartaee;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pass-through behaviour, verified against a fake upstream through the
 * {@link HayaiUpstream} seam: no server, no network.
 */
class HayaiClientTest {

    private record Sent(String method, String pathAndQuery, String bearerToken,
                        byte[] body, String contentType) {
    }

    private static AccessTokenProvider tokenProvider() {
        HayaiConfig config = new HayaiConfig(Map.of(
                "HAYAI_CLIENT_ID", "test-client-id",
                "HAYAI_SERVICE_ACCOUNT", "test-service-account",
                "HAYAI_APP_PASSWORD", "test-app-password"));
        return new AccessTokenProvider(
                config,
                form -> new TokenFetcher.TokenResponse("token-1", 3600),
                Clock.systemUTC(), Duration.ofSeconds(30));
    }

    @Test
    void formatsCallsApiWithBearerToken() {
        List<Sent> sent = new ArrayList<>();
        HayaiClient client = new HayaiClient(tokenProvider(), (method, path, token, body, type) -> {
            sent.add(new Sent(method, path, token, body, type));
            return new HayaiUpstream.UpstreamResponse(
                    200, "application/json", "[\"UBL_2_1\"]".getBytes(StandardCharsets.UTF_8));
        });

        HayaiUpstream.UpstreamResponse response = client.formats();

        assertEquals(200, response.status());
        assertEquals(1, sent.size());
        assertEquals("GET", sent.get(0).method());
        assertEquals("/api/v1/documents/formats", sent.get(0).pathAndQuery());
        assertEquals("token-1", sent.get(0).bearerToken());
    }

    @Test
    void convertPasses422DiagnosticsThroughUnchanged() {
        byte[] diagnostics = ("{\"code\":\"VALIDATION_FAILED\",\"diagnostics\":"
                + "[\"payable amount does not match line totals\"]}")
                .getBytes(StandardCharsets.UTF_8);
        List<Sent> sent = new ArrayList<>();
        HayaiClient client = new HayaiClient(tokenProvider(), (method, path, token, body, type) -> {
            sent.add(new Sent(method, path, token, body, type));
            return new HayaiUpstream.UpstreamResponse(422, "application/json", diagnostics);
        });

        byte[] document = "<Invoice/>".getBytes(StandardCharsets.UTF_8);
        HayaiUpstream.UpstreamResponse response =
                client.convert(document, "application/xml", "UBL_2_1");

        assertEquals(422, response.status());
        assertEquals("application/json", response.contentType());
        assertArrayEquals(diagnostics, response.body());
        assertEquals("POST", sent.get(0).method());
        assertEquals("/api/v1/documents/convert?targetFormat=UBL_2_1", sent.get(0).pathAndQuery());
        assertArrayEquals(document, sent.get(0).body());
        assertEquals("application/xml", sent.get(0).contentType());
    }

    @Test
    void resourceReturnsUpstreamStatusBodyAndContentType() {
        byte[] diagnostics = "{\"code\":\"VALIDATION_FAILED\"}".getBytes(StandardCharsets.UTF_8);
        HayaiClient client = new HayaiClient(tokenProvider(),
                (method, path, token, body, type) ->
                        new HayaiUpstream.UpstreamResponse(422, "application/json", diagnostics));
        ExampleResource resource = new ExampleResource(client);

        try (Response response = resource.detect(
                "<Invoice/>".getBytes(StandardCharsets.UTF_8), "application/xml")) {
            assertEquals(422, response.getStatus());
            assertEquals("application/json", response.getMediaType().toString());
            assertArrayEquals(diagnostics, (byte[]) response.getEntity());
        }
    }
}
