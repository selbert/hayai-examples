<?php

use App\Http\Controllers\ExampleController;
use Illuminate\Support\Facades\Route;

// Demo routes for the Hayai example. Remove or protect them before
// deploying anything based on this example.
Route::prefix('example')->group(function () {
    Route::get('/formats', [ExampleController::class, 'formats']);
    Route::post('/detect', [ExampleController::class, 'detect']);
    Route::post('/validate', [ExampleController::class, 'validateDocument']);
    Route::post('/parse', [ExampleController::class, 'parse']);
    Route::post('/preflight', [ExampleController::class, 'preflight']);
    Route::post('/convert', [ExampleController::class, 'convert']);
});
