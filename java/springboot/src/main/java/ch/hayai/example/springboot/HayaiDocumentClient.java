package ch.hayai.example.springboot;

import java.io.IOException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Calls the Hayai document API through the authenticated
 * {@code hayaiRestClient} bean (see {@link HayaiOAuth2Config}); the OAuth2
 * interceptor on that client attaches the cached JWT, so there is no
 * token handling in this class at all.
 *
 * <p>Methods return the raw {@link ResponseEntity} -- status, body and
 * content type exactly as Hayai sent them -- instead of throwing on error
 * statuses or mapping bodies to DTOs. That pass-through is deliberate:
 * Hayai validation is strict and fail-closed, so an invalid document or a
 * conversion that would lose information comes back as {@code 422} with
 * explicit diagnostics. Those diagnostics are information your integration
 * must branch on and surface, not flatten into a generic exception. In a
 * real integration you would map the success bodies to your own DTOs after
 * checking the status.
 */
@Component
public class HayaiDocumentClient {

    private final RestClient hayaiRestClient;

    public HayaiDocumentClient(RestClient hayaiRestClient) {
        this.hayaiRestClient = hayaiRestClient;
    }

    /** Lists the document formats Hayai can detect, parse and convert. */
    public ResponseEntity<byte[]> formats() {
        return hayaiRestClient.get()
                .uri("/api/v1/documents/formats")
                .exchange((request, response) -> passThrough(response));
    }

    /**
     * Detects the format and document type of a raw document payload.
     * Requires the {@code hayai:detect} scope.
     */
    public ResponseEntity<byte[]> detect(byte[] document, MediaType contentType) {
        return hayaiRestClient.post()
                .uri("/api/v1/documents/detect")
                .contentType(contentTypeOrDefault(contentType))
                .body(document)
                .exchange((request, response) -> passThrough(response));
    }

    /**
     * Converts a raw document to {@code targetFormat} (a versioned format
     * id such as {@code UBL_2_1}; see {@link #formats()}). Requires the
     * {@code hayai:convert} scope. Validation is strict by default: an
     * invalid document or a conversion that would lose information is
     * refused with {@code 422} and explicit diagnostics instead of being
     * silently degraded.
     */
    public ResponseEntity<byte[]> convert(String targetFormat, byte[] document, MediaType contentType) {
        return hayaiRestClient.post()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v1/documents/convert")
                        .queryParam("targetFormat", targetFormat)
                        .build())
                .contentType(contentTypeOrDefault(contentType))
                .body(document)
                .exchange((request, response) -> passThrough(response));
    }

    private static MediaType contentTypeOrDefault(MediaType contentType) {
        return contentType != null ? contentType : MediaType.APPLICATION_OCTET_STREAM;
    }

    /**
     * Rebuilds the Hayai response with its status, body and content type.
     * Other upstream headers are dropped on purpose: hop-by-hop headers
     * such as {@code Transfer-Encoding} must not be replayed to our own
     * caller. Using {@code exchange} (rather than {@code retrieve}) is
     * what keeps error statuses like {@code 422} from being turned into
     * exceptions.
     */
    private static ResponseEntity<byte[]> passThrough(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws IOException {
        byte[] body = response.getBody().readAllBytes();
        HttpHeaders headers = new HttpHeaders();
        MediaType contentType = response.getHeaders().getContentType();
        if (contentType != null) {
            headers.setContentType(contentType);
        }
        return new ResponseEntity<>(body, headers, response.getStatusCode());
    }
}
