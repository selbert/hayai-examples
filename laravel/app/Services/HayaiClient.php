<?php

namespace App\Services;

use Illuminate\Http\Client\Response;
use Illuminate\Support\Facades\Cache;
use Illuminate\Support\Facades\Http;
use InvalidArgumentException;

/**
 * Hayai machine client. Authentication: the per-tenant service-account
 * username and app password are exchanged for a short-lived Bearer JWT
 * (OAuth2 client_credentials grant), cached until shortly before expiry
 * and refreshed once on 401. There is deliberately no provider client
 * secret and no raw X-Api-Key header; customers never receive one.
 *
 * In Symfony the same shape applies: inject HttpClientInterface and
 * read the same env vars via %env(...)% parameters.
 */
class HayaiClient
{
    public function __construct(private readonly array $config)
    {
        $missing = array_filter(
            ['client_id', 'service_account', 'app_password'],
            fn (string $key) => empty($this->config[$key])
        );
        if ($missing !== []) {
            // Fail closed at startup, not on the first document.
            throw new InvalidArgumentException(
                'missing Hayai configuration: '.implode(', ', $missing)
            );
        }
    }

    public static function fromConfig(): self
    {
        return new self(config('hayai'));
    }

    private function accessToken(bool $forceRefresh = false): string
    {
        // Re-exchanging the app password IS the refresh (this grant has
        // no refresh token). Cache key includes the service account so
        // tenants never share a token.
        $cacheKey = 'hayai-token:'.$this->config['service_account'];
        if (! $forceRefresh && ($cached = Cache::get($cacheKey)) !== null) {
            return $cached;
        }
        $response = Http::asForm()->timeout(30)->post($this->config['token_url'], [
            'grant_type' => 'client_credentials',
            'client_id' => $this->config['client_id'],
            'username' => $this->config['service_account'],
            'password' => $this->config['app_password'],
            'scope' => $this->config['scopes'],
            // deliberately no client_secret
        ]);
        if (! $response->successful()) {
            throw new HayaiException($response->status(), $response->body());
        }
        $token = $response->json('access_token');
        $expiresIn = (int) ($response->json('expires_in') ?? 300);
        Cache::put($cacheKey, $token, max(1, $expiresIn - 30));

        return $token;
    }

    private function request(string $method, string $path, array $options = []): Response
    {
        $response = null;
        for ($attempt = 0; $attempt < 2; $attempt++) {
            // Refresh once on 401, never loop.
            $response = Http::withToken($this->accessToken($attempt === 1))
                ->timeout(30)
                ->send($method, $this->config['api_url'].$path, $options);
            if ($response->status() !== 401 || $attempt === 1) {
                break;
            }
        }
        if ($response->status() >= 400) {
            throw new HayaiException(
                $response->status(),
                $response->body(),
                $response->json('errorCode'),
                $response->json('diagnostics') ?? [],
            );
        }

        return $response;
    }

    public function formats(): Response
    {
        return $this->request('GET', '/api/v1/documents/formats');
    }

    public function detect(string $document): Response
    {
        return $this->request('POST', '/api/v1/documents/detect', ['body' => $document]);
    }

    public function validate(string $document): Response
    {
        return $this->request('POST', '/api/v1/documents/validate', ['body' => $document]);
    }

    public function parse(string $document): Response
    {
        return $this->request('POST', '/api/v1/documents/parse', ['body' => $document]);
    }

    /** Ask whether strict conversion would succeed, without converting. */
    public function preflight(string $document, string $targetFormat): Response
    {
        return $this->request('POST', '/api/v1/documents/preflight', [
            'json' => ['content' => $document, 'targetFormat' => $targetFormat],
        ]);
    }

    /**
     * Detailed conversion: diagnostics/LOSS_* warnings stay visible.
     * Strict is the default; best-effort is an explicit opt-in and may
     * be refused with 403 by deployments that lock it.
     */
    public function convertDetailed(
        string $document,
        string $targetFormat,
        bool $failOnValidationError = true,
    ): Response {
        return $this->request('POST', '/api/v1/documents/convert/detailed', [
            'json' => [
                'content' => $document,
                'targetFormat' => $targetFormat,
                'failOnValidationError' => $failOnValidationError,
            ],
        ]);
    }

    /** One bounded batch; each item reports its own outcome. */
    public function convertBatch(array $documents, string $targetFormat): Response
    {
        $items = [];
        foreach (array_values($documents) as $i => $document) {
            $items[] = [
                'clientReference' => 'item-'.($i + 1),
                'content' => $document,
                'targetFormat' => $targetFormat,
            ];
        }

        return $this->request('POST', '/api/v1/documents/convert/batch', [
            'json' => ['items' => $items],
        ]);
    }
}
