<?php

namespace App\Services;

use RuntimeException;

/**
 * A non-2xx Hayai response, surfaced unchanged. 401/403 =
 * authentication/scope, 413 = payload limits, 422 = strict validation
 * refused the document; $diagnostics carries the structured entries
 * (including LOSS_* warnings) and must never be swallowed.
 */
class HayaiException extends RuntimeException
{
    public function __construct(
        public readonly int $status,
        public readonly string $body,
        public readonly ?string $errorCode = null,
        public readonly array $diagnostics = [],
    ) {
        parent::__construct(
            "Hayai returned {$status} ({$errorCode}): ".substr($body, 0, 500)
        );
    }
}
