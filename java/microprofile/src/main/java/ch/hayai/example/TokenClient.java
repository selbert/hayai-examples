package ch.hayai.example;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Form;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * Typed MicroProfile Rest Client for the identity provider's token
 * endpoint.
 *
 * <p>The configured base URL ({@code hayai-token/mp-rest/url}, mapped from
 * the {@code HAYAI_TOKEN_URL} environment variable) <em>is</em> the full
 * token endpoint -- by default
 * {@code https://auth.hayai.ch/application/o/token/} -- which is why this
 * interface and its method carry no {@code @Path}.
 *
 * <p>Hayai machine authentication is the OAuth2 {@code client_credentials}
 * grant where the caller identifies itself with its per-tenant
 * service-account username and app password instead of a shared provider
 * client secret:
 *
 * <pre>
 * POST https://auth.hayai.ch/application/o/token/
 * Content-Type: application/x-www-form-urlencoded
 *
 * grant_type=client_credentials
 * &amp;client_id=&lt;client id&gt;
 * &amp;username=&lt;service-account username&gt;
 * &amp;password=&lt;app password&gt;
 * &amp;scope=hayai:detect hayai:validate hayai:parse hayai:convert
 * </pre>
 *
 * <p>Note what is <b>not</b> in that request: a {@code client_secret}.
 * Customers never receive one. The app password is the credential; it is
 * scoped to your tenant and to the operations your key was created for,
 * and it can be rotated or revoked independently of every other customer.
 *
 * <p>This typed call exists because MicroProfile has no OIDC client
 * specification: there is no standard MicroProfile API that performs this
 * grant for you (MicroProfile JWT Authentication covers verifying
 * incoming tokens server-side). {@link TokenProvider} builds the form,
 * calls this client, and caches the returned JWT until shortly before it
 * expires. There is no refresh token in this grant; re-exchanging the app
 * password <em>is</em> the refresh, and there is never a token request per
 * document.
 */
@RegisterRestClient(configKey = "hayai-token")
public interface TokenClient {

    /**
     * Exchanges the service-account username and app password for a
     * short-lived JWT.
     *
     * @param form form parameters {@code grant_type}, {@code client_id},
     *             {@code username}, {@code password} and {@code scope}
     *             (see {@link TokenProvider#buildTokenForm()}); deliberately
     *             no {@code client_secret}
     */
    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    TokenResponse token(Form form);
}
