package ch.hayai.example;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.inject.RestClient;

/**
 * Small demo endpoints that proxy to Hayai through {@link HayaiClient},
 * so you can try the authenticated integration with curl:
 *
 * <pre>
 * curl http://localhost:9080/example/formats
 * curl -X POST --data-binary @invoice.xml http://localhost:9080/example/detect
 * curl -X POST --data-binary @invoice.xml \
 *   'http://localhost:9080/example/convert?targetFormat=UBL_2_1'
 * </pre>
 *
 * <p>This resource intentionally has no authentication of its own -- it is
 * a local example, not a service to deploy as-is. The Hayai calls it makes
 * are authenticated with your service-account JWT (see
 * {@link BearerTokenFilter}).
 */
@Path("/example")
public class ExampleResource {

    @Inject
    @RestClient
    HayaiClient hayai;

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
    public Response detect(byte[] document) {
        return passThrough(hayai.detect(document == null ? new byte[0] : document));
    }

    @POST
    @Path("/convert")
    @Consumes(MediaType.WILDCARD)
    @Produces(MediaType.WILDCARD)
    public Response convert(@QueryParam("targetFormat") String targetFormat,
                            byte[] document) {
        return passThrough(hayai.convert(
                targetFormat, document == null ? new byte[0] : document));
    }

    /**
     * Rebuilds the Hayai response with its status, body and content type,
     * so error codes and diagnostics survive the proxy hop unchanged. A
     * {@code 422} from Hayai (invalid document, or a conversion that would
     * lose information) is information your integration should branch on
     * and surface, not flatten into a generic error.
     */
    private static Response passThrough(Response upstream) {
        try (upstream) {
            byte[] body = upstream.hasEntity()
                    ? upstream.readEntity(byte[].class)
                    : new byte[0];
            return Response.status(upstream.getStatus())
                    .entity(body)
                    .type(upstream.getMediaType())
                    .build();
        }
    }
}
