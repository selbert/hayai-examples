<?php

namespace Tests\Feature;

use App\Services\HayaiClient;
use App\Services\HayaiException;
use GuzzleHttp\Handler\MockHandler;
use GuzzleHttp\HandlerStack;
use GuzzleHttp\Middleware;
use GuzzleHttp\Psr7\Response;
use Illuminate\Support\Facades\Cache;
use Illuminate\Support\Facades\Http;
use Tests\TestCase;

/**
 * Mock-HTTP tests: no live Hayai, no real credentials (placeholders).
 *
 * The token exchange runs through league/oauth2-client on Guzzle, so
 * it is stubbed with a Guzzle MockHandler injected into HayaiClient;
 * Laravel's Http::fake only covers the document calls.
 */
class HayaiClientTest extends TestCase
{
    /** @var array<int, array{request: \Psr\Http\Message\RequestInterface}> */
    private array $tokenHistory = [];

    private function tokenResponse(string $jwt = 'test-jwt'): Response
    {
        return new Response(200, ['Content-Type' => 'application/json'], json_encode([
            'access_token' => $jwt, 'token_type' => 'Bearer', 'expires_in' => 300,
        ]));
    }

    /** @param Response[] $tokenResponses queued token-endpoint replies */
    private function client(array $tokenResponses = []): HayaiClient
    {
        Cache::flush();
        $this->tokenHistory = [];
        $stack = HandlerStack::create(new MockHandler(
            $tokenResponses !== [] ? $tokenResponses : [$this->tokenResponse()]
        ));
        $stack->push(Middleware::history($this->tokenHistory));

        return new HayaiClient([
            'client_id' => '<client-id-placeholder>',
            'service_account' => '<service-account-placeholder>',
            'app_password' => '<app-password-placeholder>',
            'api_url' => 'https://app.hayai.ch',
            'token_url' => 'https://auth.hayai.ch/application/o/token/',
            'scopes' => 'hayai:detect hayai:convert',
        ], $stack);
    }

    public function test_token_exchange_has_no_client_secret_and_bearer_is_sent(): void
    {
        Http::fake(['app.hayai.ch/*' => Http::response([['id' => 'UBL_2_1']])]);

        $this->client()->formats();

        $this->assertCount(1, $this->tokenHistory);
        $tokenRequest = $this->tokenHistory[0]['request'];
        $this->assertSame('POST', $tokenRequest->getMethod());
        parse_str((string) $tokenRequest->getBody(), $form);
        // Exactly Hayai's hybrid form: no client_secret key at all,
        // not even an empty one.
        $this->assertSame([
            'client_id' => '<client-id-placeholder>',
            'grant_type' => 'client_credentials',
            'username' => '<service-account-placeholder>',
            'password' => '<app-password-placeholder>',
            'scope' => 'hayai:detect hayai:convert',
        ], $form);
        Http::assertSent(fn ($request) => str_contains($request->url(), 'app.hayai.ch')
            && $request->hasHeader('Authorization', 'Bearer test-jwt'));
    }

    public function test_token_is_cached_across_calls(): void
    {
        Http::fake(['app.hayai.ch/*' => Http::response([['id' => 'UBL_2_1']])]);

        $client = $this->client();
        $client->formats();
        $client->formats();

        $this->assertCount(1, $this->tokenHistory);
    }

    public function test_401_refreshes_token_exactly_once(): void
    {
        Http::fake([
            'app.hayai.ch/*' => Http::sequence()
                ->push('', 401)
                ->push([['id' => 'UBL_2_1']], 200),
        ]);

        $client = $this->client([$this->tokenResponse('test-jwt-1'), $this->tokenResponse('test-jwt-2')]);
        $client->formats();

        $this->assertCount(2, $this->tokenHistory);
        Http::assertSentCount(2);
        $recorded = Http::recorded();
        $this->assertTrue($recorded[1][0]->hasHeader('Authorization', 'Bearer test-jwt-2'));
    }

    public function test_token_endpoint_error_surfaces_status_and_body(): void
    {
        Http::fake(['app.hayai.ch/*' => Http::response([['id' => 'UBL_2_1']])]);

        $client = $this->client([new Response(
            401,
            ['Content-Type' => 'application/json'],
            json_encode(['error' => 'invalid_client'])
        )]);

        try {
            $client->formats();
            $this->fail('expected HayaiException');
        } catch (HayaiException $e) {
            $this->assertSame(401, $e->status);
            $this->assertStringContainsString('invalid_client', $e->body);
        }
    }

    public function test_422_diagnostics_and_loss_warnings_surface(): void
    {
        Http::fake([
            'app.hayai.ch/*' => Http::response([
                'status' => 422,
                'errorCode' => 'VALIDATION_FAILED',
                'message' => 'refused',
                'diagnostics' => [['code' => 'LOSS_ATTACHMENT', 'severity' => 'ERROR']],
            ], 422),
        ]);

        try {
            $this->client()->convertDetailed('<Invoice/>', 'UBL_2_1');
            $this->fail('expected HayaiException');
        } catch (HayaiException $e) {
            $this->assertSame(422, $e->status);
            $this->assertSame('LOSS_ATTACHMENT', $e->diagnostics[0]['code']);
        }
    }
}
