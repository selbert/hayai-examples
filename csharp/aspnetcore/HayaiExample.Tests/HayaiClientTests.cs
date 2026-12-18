using System.Net;
using System.Text;
using Duende.AccessTokenManagement;
using HayaiExample;
using Microsoft.Extensions.DependencyInjection;
using Xunit;

namespace HayaiExample.Tests;

/// <summary>
/// Mock-HTTP tests: no live Hayai, no real credentials. The client is
/// resolved through the real DI registration
/// (<see cref="HayaiClientRegistration.AddHayaiClient"/>), with the
/// primary handlers of both the API client and the Duende token
/// backchannel replaced by one stub, so the exact token form produced
/// by Duende.AccessTokenManagement is asserted.
/// </summary>
public sealed class HayaiClientTests
{
    private sealed class StubHandler(
        Func<HttpRequestMessage, string, HttpResponseMessage> respondApi,
        Func<HttpResponseMessage>? respondToken = null) : HttpMessageHandler
    {
        private int _tokenSequence;

        public List<string> TokenBodies { get; } = [];
        public List<string?> TokenAuthorizationHeaders { get; } = [];
        public List<string?> AuthorizationHeaders { get; } = [];
        public List<string> ApiBodies { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null
                ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            if (request.RequestUri!.Host == "auth.hayai.ch")
            {
                TokenBodies.Add(body);
                TokenAuthorizationHeaders.Add(request.Headers.Authorization?.ToString());
                // Sequential tokens so a forced renewal is observable.
                return respondToken?.Invoke()
                    ?? Json($$"""{"access_token":"test-jwt-{{++_tokenSequence}}","expires_in":300,"token_type":"Bearer"}""");
            }
            AuthorizationHeaders.Add(request.Headers.Authorization?.ToString());
            ApiBodies.Add(body);
            return respondApi(request, body);
        }

        public static HttpResponseMessage Json(string body, HttpStatusCode status = HttpStatusCode.OK) =>
            new(status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
    }

    private static HayaiClient Create(
        StubHandler handler, out ServiceProvider provider)
    {
        var services = new ServiceCollection();
        services.AddLogging();
        services.AddHayaiClient(new HayaiOptions
        {
            ClientId = "hayai-machine-client-id",
            ServiceAccount = "hayai-tenant-service-account",
            AppPassword = "app-password-placeholder",
        });
        // Replace the primary handlers (API + token backchannel) with
        // the stub; everything else is the production registration.
        services.AddHttpClient<HayaiClient>()
            .ConfigurePrimaryHttpMessageHandler(() => handler);
        services.AddHttpClient(
                ClientCredentialsTokenManagementDefaults.BackChannelHttpClientName)
            .ConfigurePrimaryHttpMessageHandler(() => handler);
        provider = services.BuildServiceProvider();
        return provider.GetRequiredService<HayaiClient>();
    }

    private static Dictionary<string, string> ParseForm(string body) =>
        body.Split('&', StringSplitOptions.RemoveEmptyEntries)
            .Select(pair => pair.Split('=', 2))
            .ToDictionary(
                pair => Uri.UnescapeDataString(pair[0].Replace('+', ' ')),
                pair => Uri.UnescapeDataString(pair[1].Replace('+', ' ')));

    [Fact]
    public async Task TokenExchangeExactFormNoClientSecretAndTokenIsCached()
    {
        var handler = new StubHandler((_, _) => StubHandler.Json("""[{"id":"UBL_2_1"}]"""));
        var client = Create(handler, out var provider);
        await using var _ = provider;

        await client.FormatsAsync();
        await client.FormatsAsync();

        // Exactly the Hayai hybrid form, nothing more: client_credentials
        // grant, public client_id in the body, service-account
        // username/password, space-separated scopes, NO client_secret
        // and no Basic Authorization header on the token request.
        var form = ParseForm(handler.TokenBodies.Single());
        Assert.Equal(5, form.Count);
        Assert.Equal("client_credentials", form["grant_type"]);
        Assert.Equal("hayai-machine-client-id", form["client_id"]);
        Assert.Equal("hayai-tenant-service-account", form["username"]);
        Assert.Equal("app-password-placeholder", form["password"]);
        Assert.Equal(
            "hayai:detect hayai:validate hayai:parse hayai:convert", form["scope"]);
        Assert.False(form.ContainsKey("client_secret"));
        Assert.Null(handler.TokenAuthorizationHeaders.Single());

        // Second call reuses the cached token (one token request total)
        // and both API calls carry it as Bearer.
        Assert.Equal(
            ["Bearer test-jwt-1", "Bearer test-jwt-1"], handler.AuthorizationHeaders);
    }

    [Fact]
    public async Task UnauthorizedRefreshesTokenExactlyOnce()
    {
        var apiCalls = 0;
        var handler = new StubHandler((_, _) =>
            StubHandler.Json("{}", ++apiCalls == 1
                ? HttpStatusCode.Unauthorized : HttpStatusCode.OK));
        var client = Create(handler, out var provider);
        await using var _ = provider;

        await client.DetectAsync("<Invoice/>"u8.ToArray());

        Assert.Equal(2, apiCalls);
        Assert.Equal(2, handler.TokenBodies.Count);
        // The retry carries the freshly exchanged token, not the
        // rejected cached one, and resends the identical body.
        Assert.Equal(
            ["Bearer test-jwt-1", "Bearer test-jwt-2"], handler.AuthorizationHeaders);
        Assert.Equal(["<Invoice/>", "<Invoice/>"], handler.ApiBodies);
    }

    [Fact]
    public async Task TokenFailureFailsClosedWithoutCallingTheApi()
    {
        var handler = new StubHandler(
            (_, _) => StubHandler.Json("[]"),
            () => StubHandler.Json(
                """{"error":"invalid_grant","error_description":"bad app password"}""",
                HttpStatusCode.BadRequest));
        var client = Create(handler, out var provider);
        await using var _ = provider;

        var ex = await Assert.ThrowsAsync<HayaiException>(() => client.FormatsAsync());
        Assert.Equal(401, ex.Status);
        Assert.Equal("invalid_grant", ex.ErrorCode);
        Assert.Contains("bad app password", ex.Body);
        // No document is ever sent without a token.
        Assert.Empty(handler.AuthorizationHeaders);
    }

    [Fact]
    public async Task UnprocessableEntityDiagnosticsSurface()
    {
        var handler = new StubHandler((_, _) => StubHandler.Json(
            """{"status":422,"errorCode":"VALIDATION_FAILED","message":"refused","diagnostics":[{"code":"LOSS_ATTACHMENT","severity":"ERROR"}]}""",
            HttpStatusCode.UnprocessableEntity));
        var client = Create(handler, out var provider);
        await using var _ = provider;

        var ex = await Assert.ThrowsAsync<HayaiException>(() =>
            client.ConvertDetailedAsync("<Invoice/>"u8.ToArray(), "UBL_2_1"));
        Assert.Equal(422, ex.Status);
        Assert.Contains("LOSS_ATTACHMENT", ex.Diagnostics!.Value.GetRawText());
    }
}
