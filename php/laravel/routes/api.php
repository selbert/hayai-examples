<?php

use App\Http\Controllers\ExampleController;
use Illuminate\Support\Facades\Route;

// Demo routes for the Hayai example. Remove or protect them before
// deploying anything based on this example.
//
// Laravel 12 does not register routes/api.php by default: add
// `api: __DIR__.'/../routes/api.php'` to the withRouting(...) call in
// bootstrap/app.php (or run `php artisan install:api` before copying
// this file; that also installs Sanctum, which this example does not
// need). The framework applies its default /api prefix to this file,
// so the demo endpoints live under /api/example/... .
Route::prefix('example')->group(function () {
    Route::get('/formats', [ExampleController::class, 'formats']);
    Route::post('/detect', [ExampleController::class, 'detect']);
    Route::post('/validate', [ExampleController::class, 'validateDocument']);
    Route::post('/parse', [ExampleController::class, 'parse']);
    Route::post('/preflight', [ExampleController::class, 'preflight']);
    Route::post('/convert', [ExampleController::class, 'convert']);
});
