using System.Net;
using System.Text;
using HayaiExample;
using Microsoft.Extensions.Options;
using Xunit;

namespace HayaiExample.Tests;

/// <summary>Mock-HTTP tests: no live Hayai, no real credentials.</summary>
public sealed class HayaiClientTests
{
    private sealed class StubHandler(
        Func<HttpRequestMessage, string, HttpResponseMessage> respond) : HttpMessageHandler
    {
        public List<string> TokenBodies { get; } = [];
        public List<string?> AuthorizationHeaders { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(
            HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var body = request.Content is null
                ? "" : await request.Content.ReadAsStringAsync(cancellationToken);
            if (request.RequestUri!.Host == "auth.hayai.ch")
            {
                TokenBodies.Add(body);
                return Json("""{"access_token":"test-jwt","expires_in":300}""");
            }
            AuthorizationHeaders.Add(request.Headers.Authorization?.ToString());
            return respond(request, body);
        }

        public static HttpResponseMessage Json(string body, HttpStatusCode status = HttpStatusCode.OK) =>
            new(status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
    }

    private static (HayaiClient Client, StubHandler Handler) Create(
        Func<HttpRequestMessage, string, HttpResponseMessage> respond)
    {
        var handler = new StubHandler(respond);
        var options = Options.Create(new HayaiOptions
        {
            ClientId = "<client-id-placeholder>",
            ServiceAccount = "<service-account-placeholder>",
            AppPassword = "<app-password-placeholder>",
        });
        return (new HayaiClient(new HttpClient(handler), options), handler);
    }

    [Fact]
    public async Task TokenExchangeHasNoClientSecretAndBearerIsSent()
    {
        var (client, handler) = Create((_, _) => StubHandler.Json("""[{"id":"UBL_2_1"}]"""));
        await client.FormatsAsync();
        Assert.DoesNotContain("client_secret", handler.TokenBodies.Single());
        Assert.Contains("grant_type=client_credentials", handler.TokenBodies.Single());
        Assert.Equal("Bearer test-jwt", handler.AuthorizationHeaders.Single());
    }

    [Fact]
    public async Task UnauthorizedRefreshesTokenExactlyOnce()
    {
        var apiCalls = 0;
        var (client, handler) = Create((_, _) =>
            StubHandler.Json("{}", ++apiCalls == 1 ? HttpStatusCode.Unauthorized : HttpStatusCode.OK));
        await client.DetectAsync("<Invoice/>"u8.ToArray());
        Assert.Equal(2, apiCalls);
        Assert.Equal(2, handler.TokenBodies.Count);
    }

    [Fact]
    public async Task UnprocessableEntityDiagnosticsSurface()
    {
        var (client, _) = Create((_, _) => StubHandler.Json(
            """{"status":422,"errorCode":"VALIDATION_FAILED","message":"refused","diagnostics":[{"code":"LOSS_ATTACHMENT","severity":"ERROR"}]}""",
            HttpStatusCode.UnprocessableEntity));
        var ex = await Assert.ThrowsAsync<HayaiException>(() =>
            client.ConvertDetailedAsync("<Invoice/>"u8.ToArray(), "UBL_2_1"));
        Assert.Equal(422, ex.Status);
        Assert.Contains("LOSS_ATTACHMENT", ex.Diagnostics!.Value.GetRawText());
    }
}
