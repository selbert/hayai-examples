<?php

namespace App\Services;

use GuzzleHttp\Client;
use GuzzleHttp\Exception\BadResponseException;
use GuzzleHttp\HandlerStack;
use Illuminate\Http\Client\Response;
use Illuminate\Support\Facades\Cache;
use Illuminate\Support\Facades\Http;
use InvalidArgumentException;
use League\OAuth2\Client\Provider\Exception\IdentityProviderException;
use Psr\Http\Message\RequestInterface;
use Psr\Http\Message\ResponseInterface;
use UnexpectedValueException;

/**
 * Hayai machine client. The OAuth2 token exchange uses the ecosystem
 * client league/oauth2-client (see HayaiOAuthProvider); document calls
 * use Laravel's HTTP client and the token lives in Laravel's cache.
 * Authentication: the per-tenant service-account username and app
 * password are exchanged for a short-lived Bearer JWT (OAuth2
 * client_credentials grant), cached until shortly before expiry and
 * refreshed once on 401. There is deliberately no provider client
 * secret and no raw X-Api-Key header; customers never receive one.
 *
 * In Symfony the same shape applies: the same league provider, a
 * PSR-6 cache pool instead of the Cache facade, and the same env vars
 * read via %env(...)% parameters.
 */
class HayaiClient
{
    /** @var null|callable Guzzle handler for the token exchange (tests inject a MockHandler). */
    private $oauthHandler;

    /** @var array{status: int, body: string}|null Last token-endpoint response, for error surfacing. */
    private ?array $lastTokenResponse = null;

    public function __construct(private readonly array $config, ?callable $oauthHandler = null)
    {
        $this->oauthHandler = $oauthHandler;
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
        return new self(config('hayai') ?? []);
    }

    private function oauthProvider(): HayaiOAuthProvider
    {
        $stack = HandlerStack::create($this->oauthHandler);
        // league's IdentityProviderException carries the OAuth2 error
        // code but not the HTTP status or raw body. Capture both here
        // so token failures surface as HayaiException(status, body),
        // unchanged, like every other Hayai error.
        $capture = function (ResponseInterface $response) {
            $body = (string) $response->getBody();
            if ($response->getBody()->isSeekable()) {
                $response->getBody()->rewind();
            }
            $this->lastTokenResponse = ['status' => $response->getStatusCode(), 'body' => $body];
        };
        $stack->push(function (callable $handler) use ($capture) {
            return function (RequestInterface $request, array $options) use ($handler, $capture) {
                return $handler($request, $options)->then(
                    function (ResponseInterface $response) use ($capture) {
                        $capture($response);

                        return $response;
                    },
                    function ($reason) use ($capture) {
                        // Guzzle's http_errors middleware rejects 4xx/5xx
                        // before league parses them; capture, then rethrow
                        // so league still raises its own exception.
                        if ($reason instanceof BadResponseException) {
                            $capture($reason->getResponse());
                        }
                        throw $reason;
                    }
                );
            };
        });

        return new HayaiOAuthProvider([
            'clientId' => $this->config['client_id'],
            // Deliberately empty: customers never receive a provider
            // client secret. HayaiOAuthProvider omits the parameter
            // from the form entirely instead of sending it empty.
            'clientSecret' => '',
            // GenericProvider requires these two URLs, but the machine
            // grant never calls them (no browser sign-in, no userinfo).
            // Point them at the token endpoint rather than inventing
            // URLs; only urlAccessToken is used.
            'urlAuthorize' => $this->config['token_url'],
            'urlAccessToken' => $this->config['token_url'],
            'urlResourceOwnerDetails' => $this->config['token_url'],
        ], [
            // league talks Guzzle directly, so this leg is not covered
            // by Laravel's Http::fake in tests; inject a MockHandler
            // through the constructor there instead.
            'httpClient' => new Client(['handler' => $stack, 'timeout' => 30]),
        ]);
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
        try {
            // Hayai's hybrid grant: client_credentials plus the
            // per-tenant service account as username/password.
            $accessToken = $this->oauthProvider()->getAccessToken('client_credentials', [
                'username' => $this->config['service_account'],
                'password' => $this->config['app_password'],
                'scope' => $this->config['scopes'],
            ]);
        } catch (IdentityProviderException|UnexpectedValueException $e) {
            if ($this->lastTokenResponse !== null && $this->lastTokenResponse['status'] >= 400) {
                throw new HayaiException(
                    $this->lastTokenResponse['status'],
                    $this->lastTokenResponse['body']
                );
            }
            throw $e;
        }
        $token = $accessToken->getToken();
        $expires = $accessToken->getExpires();
        // Cache until shortly before expiry; a response without
        // expires_in gets a short assumed life, never forever.
        $ttl = $expires !== null ? max(1, $expires - time() - 30) : 270;
        Cache::put($cacheKey, $token, $ttl);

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
