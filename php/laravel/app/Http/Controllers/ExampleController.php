<?php

namespace App\Http\Controllers;

use App\Services\HayaiClient;
use App\Services\HayaiException;
use Illuminate\Http\Request;
use Illuminate\Http\Response;

/**
 * Demo endpoints proxying to Hayai. No auth of their own: local example
 * only, anyone who can reach them can spend your Hayai quota. Status,
 * body and diagnostics pass through unchanged: a 422 is information,
 * not a generic failure.
 */
class ExampleController extends Controller
{
    private readonly HayaiClient $hayai;

    public function __construct()
    {
        // HayaiClient takes an array config, so the container cannot
        // build it unaided; construct it from config/hayai.php. If you
        // prefer dependency injection, bind HayaiClient in a service
        // provider (fn () => HayaiClient::fromConfig()) and inject it.
        $this->hayai = HayaiClient::fromConfig();
    }

    private function proxy(callable $call): Response
    {
        try {
            $upstream = $call();

            return response($upstream->body(), $upstream->status())
                ->header('Content-Type', $upstream->header('Content-Type') ?? 'application/json');
        } catch (HayaiException $e) {
            return response($e->body, $e->status)->header('Content-Type', 'application/json');
        }
    }

    public function formats(): Response
    {
        return $this->proxy(fn () => $this->hayai->formats());
    }

    public function detect(Request $request): Response
    {
        return $this->proxy(fn () => $this->hayai->detect($request->getContent()));
    }

    public function validateDocument(Request $request): Response
    {
        return $this->proxy(fn () => $this->hayai->validate($request->getContent()));
    }

    public function parse(Request $request): Response
    {
        return $this->proxy(fn () => $this->hayai->parse($request->getContent()));
    }

    public function preflight(Request $request): Response
    {
        return $this->proxy(fn () => $this->hayai->preflight(
            $request->getContent(), (string) $request->query('targetFormat')
        ));
    }

    public function convert(Request $request): Response
    {
        $strict = $request->query('failOnValidationError', 'true');
        if (! in_array($strict, ['true', 'false'], true)) {
            return response(
                '{"errorCode":"BAD_REQUEST","message":"failOnValidationError must be true or false"}',
                400
            )->header('Content-Type', 'application/json');
        }

        return $this->proxy(fn () => $this->hayai->convertDetailed(
            $request->getContent(),
            (string) $request->query('targetFormat'),
            $strict === 'true',
        ));
    }
}
