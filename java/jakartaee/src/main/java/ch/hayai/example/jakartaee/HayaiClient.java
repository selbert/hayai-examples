package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * The three Hayai calls this example demonstrates. Each attaches a cached bearer
 * token (see {@link AccessTokenProvider}) and returns the upstream response
 * unchanged - status, content type and body - so Hayai's 422 validation
 * diagnostics reach the caller exactly as Hayai produced them.
 */
@ApplicationScoped
public class HayaiClient {

    private final AccessTokenProvider tokenProvider;
    private final HayaiUpstream upstream;

    @Inject
    public HayaiClient(AccessTokenProvider tokenProvider, RestHayaiUpstream upstream) {
        this(tokenProvider, (HayaiUpstream) upstream);
    }

    HayaiClient(AccessTokenProvider tokenProvider, HayaiUpstream upstream) {
        this.tokenProvider = Objects.requireNonNull(tokenProvider, "tokenProvider");
        this.upstream = Objects.requireNonNull(upstream, "upstream");
    }

    /** GET /api/v1/documents/formats - the document formats Hayai supports. */
    public HayaiUpstream.UpstreamResponse formats() {
        return upstream.send("GET", "/api/v1/documents/formats",
                tokenProvider.accessToken(), null, null);
    }

    /** POST /api/v1/documents/detect - detect the format of a raw document. */
    public HayaiUpstream.UpstreamResponse detect(byte[] document, String contentType) {
        return upstream.send("POST", "/api/v1/documents/detect",
                tokenProvider.accessToken(), document, contentType);
    }

    /**
     * POST /api/v1/documents/convert?targetFormat=... - convert a raw document,
     * e.g. {@code targetFormat} {@code UBL_2_1}.
     */
    public HayaiUpstream.UpstreamResponse convert(byte[] document, String contentType,
                                                  String targetFormat) {
        String path = "/api/v1/documents/convert?targetFormat="
                + URLEncoder.encode(targetFormat, StandardCharsets.UTF_8);
        return upstream.send("POST", path, tokenProvider.accessToken(), document, contentType);
    }
}
