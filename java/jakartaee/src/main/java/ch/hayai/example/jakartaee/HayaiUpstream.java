package ch.hayai.example.jakartaee;

/**
 * Seam for the actual HTTP call to the Hayai API.
 *
 * <p>Production code uses {@link RestHayaiUpstream} (Jakarta REST client); tests
 * supply a lambda, so status/body pass-through can be verified without a server
 * or network. The response is carried as raw status + content type + bytes so
 * that nothing - in particular Hayai's 422 validation diagnostics - is lost or
 * reinterpreted on the way through.
 */
@FunctionalInterface
public interface HayaiUpstream {

    /**
     * @param method        HTTP method ({@code GET} or {@code POST} here)
     * @param pathAndQuery  path (and query string) below the API base URL,
     *                      e.g. {@code /api/v1/documents/convert?targetFormat=UBL_2_1}
     * @param bearerToken   access token from {@link AccessTokenProvider}
     * @param body          raw request body, or {@code null} for a bodyless request
     * @param contentType   content type of {@code body}, may be {@code null}
     */
    UpstreamResponse send(String method, String pathAndQuery, String bearerToken,
                          byte[] body, String contentType);

    /** Raw upstream response, passed through to the caller unchanged. */
    record UpstreamResponse(int status, String contentType, byte[] body) {
    }
}
