<?php

// Configuration comes only from the environment; no secret is ever
// committed. Inject HAYAI_APP_PASSWORD from your secret store.
return [
    'client_id' => env('HAYAI_CLIENT_ID'),
    'service_account' => env('HAYAI_SERVICE_ACCOUNT'),
    'app_password' => env('HAYAI_APP_PASSWORD'),
    'api_url' => rtrim(env('HAYAI_API_URL', 'https://app.hayai.ch'), '/'),
    'token_url' => env('HAYAI_TOKEN_URL', 'https://auth.hayai.ch/application/o/token/'),
    // HAYAI_SCOPES is comma-separated in the shared example contract;
    // the token endpoint wants space-separated scopes.
    'scopes' => trim(str_replace(',', ' ', env(
        'HAYAI_SCOPES',
        'hayai:detect hayai:validate hayai:parse hayai:convert'
    ))),
];
