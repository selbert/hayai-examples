using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Options;

namespace HayaiExample;

/// <summary>
/// A non-2xx Hayai response, surfaced unchanged. 401/403 =
/// authentication/scope, 413 = payload limits, 422 = strict validation
/// refused the document; <see cref="Diagnostics"/> carries the structured
/// entries (including LOSS_* warnings) and must never be swallowed.
/// </summary>
public sealed class HayaiException(int status, string body, string? errorCode, JsonElement? diagnostics)
    : Exception($"Hayai returned {status} ({errorCode}): {body[..Math.Min(500, body.Length)]}")
{
    public int Status { get; } = status;
    public string Body { get; } = body;
    public string? ErrorCode { get; } = errorCode;
    public JsonElement? Diagnostics { get; } = diagnostics;
}

public sealed record HayaiResponse(int Status, string Body, string? ContentType);

/// <summary>
/// Typed Hayai client. Authentication: the per-tenant service-account
/// username and app password are exchanged for a short-lived Bearer JWT
/// (OAuth2 client_credentials grant), cached until shortly before expiry
/// and refreshed once on 401. There is deliberately no provider client
/// secret and no raw X-Api-Key header; customers never receive one.
/// Register with AddHttpClient so connection pooling/DNS rotation are
/// handled by IHttpClientFactory; add Polly resilience handlers there if
/// your platform standard requires them (retry only idempotent reads or
/// accept that a retried conversion is metered again).
/// </summary>
public sealed class HayaiClient(HttpClient http, IOptions<HayaiOptions> options)
{
    private readonly HayaiOptions _options = options.Value;
    private readonly SemaphoreSlim _tokenLock = new(1, 1);
    private string? _token;
    private DateTimeOffset _tokenExpiresAt = DateTimeOffset.MinValue;

    private async Task<string> AccessTokenAsync(bool forceRefresh, CancellationToken ct)
    {
        await _tokenLock.WaitAsync(ct);
        try
        {
            // Re-exchanging the app password IS the refresh (this grant
            // has no refresh token).
            if (!forceRefresh && _token is not null
                && DateTimeOffset.UtcNow < _tokenExpiresAt.AddSeconds(-30))
            {
                return _token;
            }
            using var content = new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["grant_type"] = "client_credentials",
                ["client_id"] = _options.ClientId,
                ["username"] = _options.ServiceAccount,
                ["password"] = _options.AppPassword,
                ["scope"] = _options.Scopes,
                // deliberately no client_secret
            });
            using var response = await http.PostAsync(_options.TokenUrl, content, ct);
            var body = await response.Content.ReadAsStringAsync(ct);
            if (!response.IsSuccessStatusCode)
            {
                throw new HayaiException((int)response.StatusCode, body, null, null);
            }
            using var payload = JsonDocument.Parse(body);
            _token = payload.RootElement.GetProperty("access_token").GetString()!;
            var expiresIn = payload.RootElement.TryGetProperty("expires_in", out var value)
                ? value.GetInt32() : 300;
            _tokenExpiresAt = DateTimeOffset.UtcNow.AddSeconds(expiresIn);
            return _token;
        }
        finally
        {
            _tokenLock.Release();
        }
    }

    private async Task<HayaiResponse> RequestAsync(
        HttpMethod method, string path, HttpContent? content, CancellationToken ct)
    {
        // Content must be re-sendable for the single 401 retry, so buffer it.
        var bytes = content is null ? null : await content.ReadAsByteArrayAsync(ct);
        var contentType = content?.Headers.ContentType;
        HttpResponseMessage? response = null;
        for (var attempt = 0; attempt < 2; attempt++)
        {
            var token = await AccessTokenAsync(forceRefresh: attempt == 1, ct);
            using var request = new HttpRequestMessage(method, $"{_options.ApiUrl}{path}");
            request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
            if (bytes is not null)
            {
                request.Content = new ByteArrayContent(bytes);
                request.Content.Headers.ContentType = contentType;
            }
            response?.Dispose();
            response = await http.SendAsync(request, ct);
            if (response.StatusCode != HttpStatusCode.Unauthorized || attempt == 1)
            {
                break;
            }
        }
        using (response)
        {
            var body = await response!.Content.ReadAsStringAsync(ct);
            if ((int)response.StatusCode >= 400)
            {
                string? errorCode = null;
                JsonElement? diagnostics = null;
                try
                {
                    using var parsed = JsonDocument.Parse(body);
                    if (parsed.RootElement.TryGetProperty("errorCode", out var code))
                    {
                        errorCode = code.GetString();
                    }
                    if (parsed.RootElement.TryGetProperty("diagnostics", out var entries))
                    {
                        diagnostics = entries.Clone();
                    }
                }
                catch (JsonException) { /* non-JSON error body: surface it raw */ }
                throw new HayaiException((int)response.StatusCode, body, errorCode, diagnostics);
            }
            return new HayaiResponse(
                (int)response.StatusCode, body,
                response.Content.Headers.ContentType?.ToString());
        }
    }

    private static ByteArrayContent Raw(byte[] document) =>
        new(document) { Headers = { ContentType = new MediaTypeHeaderValue("application/octet-stream") } };

    private static StringContent Json(object payload) =>
        new(JsonSerializer.Serialize(payload), Encoding.UTF8, "application/json");

    public Task<HayaiResponse> FormatsAsync(CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Get, "/api/v1/documents/formats", null, ct);

    public Task<HayaiResponse> DetectAsync(byte[] document, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/detect", Raw(document), ct);

    public Task<HayaiResponse> ValidateAsync(byte[] document, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/validate", Raw(document), ct);

    public Task<HayaiResponse> ParseAsync(byte[] document, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/parse", Raw(document), ct);

    /// <summary>Ask whether strict conversion would succeed, without converting.</summary>
    public Task<HayaiResponse> PreflightAsync(
        byte[] document, string targetFormat, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/preflight", Json(new
        {
            content = Encoding.UTF8.GetString(document),
            targetFormat,
        }), ct);

    /// <summary>
    /// Detailed conversion: diagnostics/LOSS_* warnings stay visible.
    /// Strict is the default; best-effort (failOnValidationError: false)
    /// is an explicit opt-in and may be refused with 403 by deployments
    /// that lock it.
    /// </summary>
    public Task<HayaiResponse> ConvertDetailedAsync(
        byte[] document, string targetFormat, bool failOnValidationError = true,
        CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/convert/detailed", Json(new
        {
            content = Encoding.UTF8.GetString(document),
            targetFormat,
            failOnValidationError,
        }), ct);

    /// <summary>One bounded batch; each item reports its own outcome.</summary>
    public Task<HayaiResponse> ConvertBatchAsync(
        IReadOnlyList<byte[]> documents, string targetFormat, CancellationToken ct = default) =>
        RequestAsync(HttpMethod.Post, "/api/v1/documents/convert/batch", Json(new
        {
            items = documents.Select((doc, i) => new
            {
                clientReference = $"item-{i + 1}",
                content = Encoding.UTF8.GetString(doc),
                targetFormat,
            }),
        }), ct);
}
