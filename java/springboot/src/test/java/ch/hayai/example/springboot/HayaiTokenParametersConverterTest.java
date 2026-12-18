package ch.hayai.example.springboot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.endpoint.DefaultOAuth2TokenRequestHeadersConverter;
import org.springframework.security.oauth2.client.endpoint.DefaultOAuth2TokenRequestParametersConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * Verifies the exact form that will be POSTed to the Hayai token endpoint,
 * by composing Spring's default parameters converter with
 * {@link HayaiTokenParametersConverter} the same way
 * {@code RestClientClientCredentialsTokenResponseClient.addParametersConverter}
 * does at runtime. No network is involved.
 */
class HayaiTokenParametersConverterTest {

    private static ClientRegistration hayaiRegistration() {
        return ClientRegistration.withRegistrationId("hayai")
                .clientId("test-client-id")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri("https://auth.hayai.ch/application/o/token/")
                .scope("hayai:detect", "hayai:validate", "hayai:parse", "hayai:convert")
                .build();
    }

    @Test
    void tokenRequestFormCarriesAppPasswordAndNoClientSecret() {
        OAuth2ClientCredentialsGrantRequest grantRequest =
                new OAuth2ClientCredentialsGrantRequest(hayaiRegistration());

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.addAll(new DefaultOAuth2TokenRequestParametersConverter<>().convert(grantRequest));
        form.addAll(new HayaiTokenParametersConverter("hayai-test-service-account", "test-app-password")
                .convert(grantRequest));

        assertThat(form.get("grant_type")).containsExactly("client_credentials");
        // With ClientAuthenticationMethod.NONE, Spring's default converter
        // puts client_id in the form body exactly once; our converter must
        // not add it again.
        assertThat(form.get("client_id")).containsExactly("test-client-id");
        assertThat(form.get("username")).containsExactly("hayai-test-service-account");
        assertThat(form.get("password")).containsExactly("test-app-password");
        assertThat(form.getFirst("scope").split(" "))
                .containsExactlyInAnyOrder(
                        "hayai:detect", "hayai:validate", "hayai:parse", "hayai:convert");
        // Customers never receive a provider client secret, so none may
        // ever appear on the token request.
        assertThat(form).doesNotContainKey("client_secret");
        assertThat(form.keySet()).containsExactlyInAnyOrder(
                "grant_type", "client_id", "username", "password", "scope");
    }

    @Test
    void tokenRequestHasNoBasicAuthorizationHeader() {
        OAuth2ClientCredentialsGrantRequest grantRequest =
                new OAuth2ClientCredentialsGrantRequest(hayaiRegistration());

        HttpHeaders headers = new DefaultOAuth2TokenRequestHeadersConverter<>().convert(grantRequest);

        // ClientAuthenticationMethod.NONE means no HTTP Basic client
        // authentication either; the app password in the form is the
        // credential.
        assertThat(headers.getFirst(HttpHeaders.AUTHORIZATION)).isNull();
    }

    @Test
    void registrationHasNoClientSecret() {
        assertThat(hayaiRegistration().getClientSecret()).isEmpty(); // Security 7 defaults an unset secret to ""
        assertThat(hayaiRegistration().getScopes()).isEqualTo(
                java.util.Set.of("hayai:detect", "hayai:validate", "hayai:parse", "hayai:convert"));
    }
}
