package ch.hayai.example;

import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * The Hayai REST client is mocked: these tests verify the demo endpoints
 * and the pass-through of Hayai status codes and bodies, without a real
 * identity provider or Hayai deployment. Token acquisition itself is
 * plain quarkus-oidc-client configuration (see application.properties).
 */
@QuarkusTest
class ExampleResourceTest {

    @Inject
    ExampleResource resource;

    @InjectMock
    @RestClient
    HayaiClient hayai;

    @Test
    void formatsArePassedThrough() {
        when(hayai.formats()).thenReturn(Response.ok("[{\"id\":\"UBL_2_1\"}]",
                MediaType.APPLICATION_JSON).build());

        Response response = resource.formats();

        assertEquals(200, response.getStatus());
        assertTrue(body(response).contains("UBL_2_1"));
    }

    @Test
    void detectPassesDocumentAndResultThrough() {
        when(hayai.detect(any())).thenReturn(Response.ok(
                "{\"detected\":true,\"format\":\"UBL_2_1\"}",
                MediaType.APPLICATION_JSON).build());

        Response response = resource.detect("<Invoice/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(200, response.getStatus());
        assertTrue(body(response).contains("\"detected\":true"));
    }

    @Test
    void hayaiRefusalKeepsItsStatusAndDiagnostics() {
        when(hayai.convert(eq("UBL_2_1"), any())).thenReturn(Response
                .status(422)
                .entity("{\"code\":\"VALIDATION_FAILED\"}")
                .type(MediaType.APPLICATION_JSON)
                .build());

        Response response = resource.convert("UBL_2_1",
                "<Invoice/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(422, response.getStatus());
        assertTrue(body(response).contains("VALIDATION_FAILED"));
    }

    private static String body(Response response) {
        return new String((byte[]) response.getEntity(), StandardCharsets.UTF_8);
    }
}
