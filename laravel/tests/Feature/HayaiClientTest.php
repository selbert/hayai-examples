<?php

namespace Tests\Feature;

use App\Services\HayaiClient;
use App\Services\HayaiException;
use Illuminate\Support\Facades\Cache;
use Illuminate\Support\Facades\Http;
use Tests\TestCase;

/** Mock-HTTP tests: no live Hayai, no real credentials (placeholders). */
class HayaiClientTest extends TestCase
{
    private function client(): HayaiClient
    {
        Cache::flush();

        return new HayaiClient([
            'client_id' => '<client-id-placeholder>',
            'service_account' => '<service-account-placeholder>',
            'app_password' => '<app-password-placeholder>',
            'api_url' => 'https://app.hayai.ch',
            'token_url' => 'https://auth.hayai.ch/application/o/token/',
            'scopes' => 'hayai:detect hayai:convert',
        ]);
    }

    public function test_token_exchange_has_no_client_secret_and_bearer_is_sent(): void
    {
        Http::fake([
            'auth.hayai.ch/*' => Http::response(['access_token' => 'test-jwt', 'expires_in' => 300]),
            'app.hayai.ch/*' => Http::response([['id' => 'UBL_2_1']]),
        ]);

        $this->client()->formats();

        Http::assertSent(fn ($request) => str_contains($request->url(), 'auth.hayai.ch')
            && ! str_contains($request->body(), 'client_secret')
            && str_contains($request->body(), 'grant_type=client_credentials'));
        Http::assertSent(fn ($request) => str_contains($request->url(), 'app.hayai.ch')
            && $request->hasHeader('Authorization', 'Bearer test-jwt'));
    }

    public function test_422_diagnostics_and_loss_warnings_surface(): void
    {
        Http::fake([
            'auth.hayai.ch/*' => Http::response(['access_token' => 'test-jwt', 'expires_in' => 300]),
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
