package ch.hayai.example.springboot;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * The one customization this example needs on top of plain Spring Security
 * client-credentials support.
 *
 * <p>A textbook {@code client_credentials} grant authenticates the client
 * itself, usually with a client secret. Hayai deliberately has no provider
 * client secret for customers to hold. Instead, the caller identifies
 * itself with its per-tenant service-account username and app password,
 * sent as two extra form parameters on the token request:
 *
 * <pre>
 * grant_type=client_credentials
 * client_id=&lt;client id&gt;
 * username=&lt;service-account username&gt;
 * password=&lt;app password&gt;
 * scope=hayai:detect hayai:validate hayai:parse hayai:convert
 * </pre>
 *
 * <p>Spring's default parameters converter already produces
 * {@code grant_type}, {@code scope} and -- because the client registration
 * uses {@code ClientAuthenticationMethod.NONE} rather than HTTP Basic --
 * {@code client_id} in the form body (it only adds {@code client_secret}
 * for the {@code client_secret_post} method, which we do not use). So this
 * converter adds exactly the two Hayai parameters and nothing else; adding
 * {@code client_id} here as well would send it twice.
 */
public class HayaiTokenParametersConverter
        implements Converter<OAuth2ClientCredentialsGrantRequest, MultiValueMap<String, String>> {

    private final String serviceAccount;
    private final String appPassword;

    public HayaiTokenParametersConverter(String serviceAccount, String appPassword) {
        this.serviceAccount = serviceAccount;
        this.appPassword = appPassword;
    }

    @Override
    public MultiValueMap<String, String> convert(OAuth2ClientCredentialsGrantRequest grantRequest) {
        MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        parameters.set("username", serviceAccount);
        parameters.set("password", appPassword);
        return parameters;
    }
}
