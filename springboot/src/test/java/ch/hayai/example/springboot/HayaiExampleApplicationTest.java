package ch.hayai.example.springboot;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

/**
 * Loads the full application context with placeholder credentials. The
 * token endpoint is never called at startup (acquisition is lazy, on the
 * first API call), and the mock web environment starts no server, so this
 * test needs no network. It proves the OAuth2 wiring -- registration with
 * no client secret, token response client, authorized-client manager and
 * the interceptor-equipped {@link RestClient} -- assembles correctly.
 */
@SpringBootTest(properties = {
        "hayai.client-id=test-client-id",
        "hayai.service-account=test-service-account",
        "hayai.app-password=test-app-password"
})
class HayaiExampleApplicationTest {

    @Autowired
    ClientRegistrationRepository clientRegistrationRepository;

    @Autowired
    OAuth2AuthorizedClientManager authorizedClientManager;

    @Autowired
    RestClient hayaiRestClient;

    @Test
    void contextLoadsWithHayaiRegistrationAndNoClientSecret() {
        assertThat(clientRegistrationRepository.findByRegistrationId("hayai")).isNotNull();
        assertThat(clientRegistrationRepository.findByRegistrationId("hayai").getClientSecret()).isEmpty(); // Security 7 defaults an unset secret to ""
        assertThat(authorizedClientManager).isNotNull();
        assertThat(hayaiRestClient).isNotNull();
    }
}
