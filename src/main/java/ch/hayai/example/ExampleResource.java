package ch.hayai.example;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Small demo endpoints that proxy to Hayai through {@link HayaiClient},
 * so you can try the authenticated integration with curl:
 *
 * <pre>
 * curl http://localhost:8080/example/formats
 * curl -X POST --data-binary @invoice.xml http://localhost:8080/example/detect
 * curl -X POST --data-binary @invoice.xml \
 *   'http://localhost:8080/example/convert?targetFormat=UBL_2_1'
 * </pre>
 *
 * <p>This resource intentionally has no authentication of its own -- it is
 * a local example, not a service to deploy as-is. The Hayai calls it makes
 * are authenticated with your service-account JWT.
 */
@Path("/example")
public class ExampleResource {

    @Inject
    @RestClient
    HayaiClient hayai;

    @GET
    @Path("/formats")
    public Response formats() {
        return passThrough(hayai.formats());
    }

    @POST
    @Path("/detect")
    @Consumes(MediaType.WILDCARD)
    public Response detect(byte[] document) {
        return passThrough(hayai.detect(document));
    }

    @POST
    @Path("/convert")
    @Consumes(MediaType.WILDCARD)
    public Response convert(@QueryParam("targetFormat") String targetFormat, byte[] document) {
        return passThrough(hayai.convert(targetFormat, document));
    }

    /**
     * Rebuilds the Hayai response with its status, body and content type,
     * so error codes and diagnostics survive the proxy hop unchanged.
     */
    private static Response passThrough(Response upstream) {
        Object entity = upstream.getEntity();
        byte[] body = switch (entity) {
            case null -> new byte[0];
            case byte[] bytes -> bytes;
            case String text -> text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            default -> upstream.readEntity(byte[].class);
        };
        return Response.status(upstream.getStatus())
                .entity(body)
                .type(upstream.getMediaType())
                .build();
    }
}
