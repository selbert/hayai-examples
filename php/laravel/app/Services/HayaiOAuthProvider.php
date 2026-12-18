<?php

namespace App\Services;

use League\OAuth2\Client\Provider\GenericProvider;

/**
 * league/oauth2-client's GenericProvider, adapted to Hayai's hybrid
 * machine grant.
 *
 * The stock provider always puts client_secret (and redirect_uri) into
 * the token-request parameters, so an empty secret would be sent as
 * "client_secret=" in the form body. Hayai customers never receive a
 * provider client secret, so the parameter must be absent, not empty.
 * Dropping empty values in this one protected extension point is the
 * only adaptation needed: grant_type=client_credentials plus the
 * username/password/scope options then produce exactly Hayai's form.
 */
class HayaiOAuthProvider extends GenericProvider
{
    protected function getAccessTokenRequest(array $params)
    {
        if (empty($params['client_secret'])) {
            unset($params['client_secret']);
        }
        if (empty($params['redirect_uri'])) {
            unset($params['redirect_uri']);
        }

        return parent::getAccessTokenRequest($params);
    }
}
