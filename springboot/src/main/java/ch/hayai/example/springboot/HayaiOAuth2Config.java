package ch.hayai.example.springboot;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.ClientCredentialsOAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.client.RestClient;

/**
 * Wires Spring Security's OAuth2 client support for Hayai machine
 * authentication. Everything here is standard Spring Security; the only
 * Hayai-specific piece is {@link HayaiTokenParametersConverter}.
 *
 * <p>The flow, once wired:
 *
 * <ol>
 *   <li>A call through the {@code hayaiRestClient} bean passes through
 *       {@link OAuth2ClientHttpRequestInterceptor}.</li>
 *   <li>The interceptor asks the {@link OAuth2AuthorizedClientManager} for
 *       an authorized client. If a still-valid JWT is cached in the
 *       {@link OAuth2AuthorizedClientService}, it is reused -- there is no
 *       token request per document.</li>
 *   <li>Otherwise the client-credentials provider performs the token
 *       request (grant type, client id, scopes, plus username and app
 *       password from our parameters converter) and caches the returned
 *       JWT until shortly before it expires. There is no refresh token in
 *       this grant; re-exchanging the app password <em>is</em> the
 *       refresh.</li>
 *   <li>The interceptor attaches the JWT as
 *       {@code Authorization: Bearer <jwt>} and the API call proceeds.</li>
 * </ol>
 *
 * <p>Note the deliberate absence of a client secret everywhere:
 * {@link ClientAuthenticationMethod#NONE} tells Spring the client does not
 * authenticate with a secret, so no {@code client_secret} form parameter
 * and no HTTP Basic {@code Authorization} header are sent to the token
 * endpoint. Customers never receive a provider client secret; the
 * per-tenant app password is the credential, and it can be rotated or
 * revoked independently of every other customer.
 */
@Configuration
public class HayaiOAuth2Config {

    /** Registration id of the Hayai machine client in this application. */
    static final String REGISTRATION_ID = "hayai";

    /**
     * The Hayai machine client registration. Built in code rather than via
     * {@code spring.security.oauth2.client.*} properties because Boot's
     * property-driven setup expects a client secret for this grant, and
     * Hayai has none -- here the "no secret" choice is explicit.
     */
    @Bean
    ClientRegistrationRepository clientRegistrationRepository(HayaiProperties properties) {
        properties.requireCredentials();
        ClientRegistration hayai = ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(properties.clientId())
                // No client secret: the service-account app password,
                // added by HayaiTokenParametersConverter, is the credential.
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(properties.tokenUrl())
                .scope(properties.scopeList())
                .build();
        return new InMemoryClientRegistrationRepository(hayai);
    }

    /**
     * Where acquired JWTs are cached (in memory, keyed by registration and
     * principal). This is what makes token acquisition happen once per JWT
     * lifetime instead of once per API call.
     */
    @Bean
    OAuth2AuthorizedClientService authorizedClientService(
            ClientRegistrationRepository clientRegistrationRepository) {
        return new InMemoryOAuth2AuthorizedClientService(clientRegistrationRepository);
    }

    /**
     * Performs the actual token request. Spring's default parameters
     * converter supplies {@code grant_type}, {@code client_id} and
     * {@code scope}; {@link HayaiTokenParametersConverter} adds the
     * service-account {@code username} and app {@code password}.
     *
     * <p>(In Spring Security 6 this class was called
     * {@code DefaultClientCredentialsTokenResponseClient} and the converter
     * was attached to a separate request-entity converter; Security 7
     * renamed it and moved {@code addParametersConverter} onto the client
     * itself. The behaviour is the same.)
     */
    @Bean
    OAuth2AccessTokenResponseClient<OAuth2ClientCredentialsGrantRequest> hayaiTokenResponseClient(
            HayaiProperties properties) {
        RestClientClientCredentialsTokenResponseClient tokenResponseClient =
                new RestClientClientCredentialsTokenResponseClient();
        tokenResponseClient.addParametersConverter(new HayaiTokenParametersConverter(
                properties.serviceAccount(), properties.appPassword()));
        return tokenResponseClient;
    }

    /**
     * Coordinates token acquisition and caching without needing a servlet
     * request, which is what a backend-to-backend integration wants: the
     * "principal" is simply this application.
     */
    @Bean
    OAuth2AuthorizedClientManager authorizedClientManager(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuth2AuthorizedClientService authorizedClientService,
            OAuth2AccessTokenResponseClient<OAuth2ClientCredentialsGrantRequest> hayaiTokenResponseClient) {
        ClientCredentialsOAuth2AuthorizedClientProvider provider =
                new ClientCredentialsOAuth2AuthorizedClientProvider();
        provider.setAccessTokenResponseClient(hayaiTokenResponseClient);

        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                        clientRegistrationRepository, authorizedClientService);
        manager.setAuthorizedClientProvider(provider);
        return manager;
    }

    /**
     * The {@link RestClient} for Hayai API calls. The OAuth2 interceptor
     * obtains (or reuses) the JWT and attaches it as a Bearer header; the
     * registration-id resolver pins every request to the Hayai
     * registration, since this client talks to Hayai only.
     */
    @Bean
    RestClient hayaiRestClient(HayaiProperties properties,
                               OAuth2AuthorizedClientManager authorizedClientManager) {
        OAuth2ClientHttpRequestInterceptor interceptor =
                new OAuth2ClientHttpRequestInterceptor(authorizedClientManager);
        interceptor.setClientRegistrationIdResolver(request -> REGISTRATION_ID);
        return RestClient.builder()
                .baseUrl(properties.apiUrl())
                .requestInterceptor(interceptor)
                .build();
    }

    /**
     * The demo endpoints have no authentication of their own -- this is a
     * local example, not a service to deploy as a public proxy holding
     * your key. (Without this bean, Spring Boot would lock every endpoint
     * behind a generated password, because the OAuth2 client starter also
     * brings in Spring Security's web support.) In your own application,
     * keep your normal security rules; the outbound Hayai authentication
     * above is independent of how your users authenticate to you.
     */
    @Bean
    SecurityFilterChain demoSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .csrf(csrf -> csrf.disable())
                .build();
    }
}
