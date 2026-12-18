using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Duende.AccessTokenManagement;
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
/// Typed Hayai client. Authentication is delegated to
/// Duende.AccessTokenManagement (see
/// <see cref="HayaiClientRegistration.AddHayaiClient"/>): the per-tenant
/// service-account username and app password are exchanged for a
/// short-lived Bearer JWT (OAuth2 client_credentials grant, no provider
/// client secret, no raw X-Api-Key header), cached by the library until
/// shortly before expiry. This class only attaches the token and, on
/// 401, forces one renewal and retries the call once.
/// </summary>
public sealed class HayaiClient(
    HttpClient http,
    IOptions<HayaiOptions> options,
    IClientCredentialsTokenManager tokenManager)
{
    private readonly HayaiOptions _options = options.Value;

    private async Task<string> AccessTokenAsync(bool forceRefresh, CancellationToken ct)
    {
        // Cached by the library; ForceTokenRenewal re-exchanges the app
        // password, which IS the refresh (this grant has no refresh
        // token).
        var result = await tokenManager.GetAccessTokenAsync(
            ClientCredentialsClientName.Parse(HayaiClientRegistration.TokenClientName),
            new TokenRequestParameters { ForceTokenRenewal = forceRefresh },
            ct);
        if (!result.Succeeded)
        {
            // Fail closed: never send a document without a token. The
            // library surfaces the OAuth error code/description but not
            // the token endpoint's HTTP status/body, so map the failure
            // to 401 with the error code preserved.
            var failure = result.FailedResult;
            var body = JsonSerializer.Serialize(new
            {
                error = failure?.Error,
                error_description = failure?.ErrorDescription,
            });
            throw new HayaiException(
                (int)HttpStatusCode.Unauthorized, body, failure?.Error, null);
        }
        return result.Token.AccessToken.ToString();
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
