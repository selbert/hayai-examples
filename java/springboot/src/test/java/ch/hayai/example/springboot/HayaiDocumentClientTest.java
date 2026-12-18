package ch.hayai.example.springboot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Exercises {@link HayaiDocumentClient} against a mock server bound to the
 * {@link RestClient} builder: correct URLs and payloads go out, and error
 * statuses come back as responses instead of exceptions. No network, no
 * OAuth2 interceptor (that wiring is covered by the context test and the
 * token-form test).
 */
class HayaiDocumentClientTest {

    private MockRestServiceServer server;
    private HayaiDocumentClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://app.hayai.ch");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new HayaiDocumentClient(builder.build());
    }

    @Test
    void formatsCallsHayaiFormatsEndpoint() {
        server.expect(requestTo("https://app.hayai.ch/api/v1/documents/formats"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("[\"UBL_2_1\"]", MediaType.APPLICATION_JSON));

        ResponseEntity<byte[]> response = client.formats();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo("[\"UBL_2_1\"]");
        server.verify();
    }

    @Test
    void convertReturns422DiagnosticsInsteadOfThrowing() {
        byte[] document = "<invoice/>".getBytes(StandardCharsets.UTF_8);
        server.expect(requestTo("https://app.hayai.ch/api/v1/documents/convert?targetFormat=UBL_2_1"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().bytes(document))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"VALIDATION_FAILED\"}"));

        ResponseEntity<byte[]> response = client.convert("UBL_2_1", document, MediaType.APPLICATION_XML);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
                .isEqualTo("{\"code\":\"VALIDATION_FAILED\"}");
        server.verify();
    }
}
