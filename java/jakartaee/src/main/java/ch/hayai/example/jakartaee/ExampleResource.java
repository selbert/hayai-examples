package ch.hayai.example.jakartaee;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.util.Objects;

/**
 * Demo endpoints that proxy to Hayai so you can try the integration with curl:
 *
 * <ul>
 *   <li>{@code GET  /example/formats}</li>
 *   <li>{@code POST /example/detect}  (raw document bytes as the body)</li>
 *   <li>{@code POST /example/convert?targetFormat=UBL_2_1} (raw document bytes)</li>
 * </ul>
 *
 * <p>Responses are pass-through: Hayai's status, content type and body are
 * returned unchanged, including 422 validation diagnostics. In your own
 * application you would typically call {@link HayaiClient} from your business
 * code instead of exposing proxy endpoints like these.
 */
@Path("/example")
@RequestScoped
public class ExampleResource {

    private final HayaiClient hayai;

    @Inject
    public ExampleResource(HayaiClient hayai) {
        this.hayai = Objects.requireNonNull(hayai, "hayai");
    }

    @GET
    @Path("/formats")
    @Produces(MediaType.WILDCARD)
    public Response formats() {
        return passThrough(hayai.formats());
    }

    @POST
    @Path("/detect")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.WILDCARD)
    public Response detect(byte[] document,
                           @HeaderParam(HttpHeaders.CONTENT_TYPE) String contentType) {
        return passThrough(hayai.detect(document, contentType));
    }

    @POST
    @Path("/convert")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.WILDCARD)
    public Response convert(byte[] document,
                            @HeaderParam(HttpHeaders.CONTENT_TYPE) String contentType,
                            @QueryParam("targetFormat") @DefaultValue("UBL_2_1") String targetFormat) {
        return passThrough(hayai.convert(document, contentType, targetFormat));
    }

    static Response passThrough(HayaiUpstream.UpstreamResponse upstream) {
        Response.ResponseBuilder builder = Response
                .status(upstream.status())
                .entity(upstream.body());
        if (upstream.contentType() != null) {
            builder.type(upstream.contentType());
        }
        return builder.build();
    }
}
