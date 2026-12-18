using Duende.AccessTokenManagement;
using Duende.IdentityModel.Client;
using Microsoft.Extensions.Options;

namespace HayaiExample;

/// <summary>
/// Registers the typed <see cref="HayaiClient"/> plus Duende
/// AccessTokenManagement (Apache-2.0) for the token exchange.
///
/// Hayai machine auth is a non-standard hybrid: an OAuth2
/// <c>client_credentials</c> grant carrying the per-tenant
/// service-account <c>username</c>/<c>password</c> (app password) as
/// extra form parameters, with deliberately NO provider client secret.
/// Duende.AccessTokenManagement supports exactly that shape:
/// <c>ClientSecret</c> is simply left unset,
/// <c>ClientCredentialStyle.PostBody</c> puts the public
/// <c>client_id</c> in the form body (no Basic header), and
/// <see cref="ClientCredentialsClient.Parameters"/> adds the
/// username/password pair. The library then owns acquisition, caching
/// (HybridCache, expiry buffer) and forced renewal; re-exchanging the
/// app password is the refresh, as this grant has no refresh token.
///
/// The library's automatic HttpClient handler + resiliency registration
/// (<c>AddClientCredentialsHttpClient</c>) is deliberately NOT used:
/// with 4.3.0 its 401 retry re-sends the same cached token instead of
/// forcing a renewal, and a token-endpoint failure is swallowed so the
/// API request goes out without an Authorization header. Using
/// <see cref="IClientCredentialsTokenManager"/> directly keeps the
/// single explicit 401 refresh-and-retry in <see cref="HayaiClient"/>
/// and fails closed before any document is sent. See the README for
/// the comparison with Microsoft.Identity.Web/MSAL and
/// Duende.IdentityModel alone.
/// </summary>
public static class HayaiClientRegistration
{
    /// <summary>Name of the Duende token client definition for Hayai.</summary>
    public const string TokenClientName = "hayai";

    public static IServiceCollection AddHayaiClient(
        this IServiceCollection services, HayaiOptions options)
    {
        services.AddSingleton(Options.Create(options));

        services.AddClientCredentialsTokenManagement()
            .AddClient(TokenClientName, client =>
            {
                client.TokenEndpoint = new Uri(options.TokenUrl);
                client.ClientId = ClientId.Parse(options.ClientId);
                // Deliberately no ClientSecret: customers never receive
                // a provider client secret. The secret is the
                // per-tenant app password, sent as the extra
                // username/password parameters below.
                client.ClientCredentialStyle = ClientCredentialStyle.PostBody;
                client.Scope = Scope.Parse(options.Scopes);
                client.Parameters.Add("username", options.ServiceAccount);
                client.Parameters.Add("password", options.AppPassword);
            });

        // Token-endpoint backchannel: same hard timeout as API calls.
        services.AddHttpClient(
            ClientCredentialsTokenManagementDefaults.BackChannelHttpClientName,
            client => client.Timeout = TimeSpan.FromSeconds(30));

        // Typed client via IHttpClientFactory: connection pooling and
        // DNS rotation are handled by the factory. Add Polly resilience
        // handlers here if your platform standard requires them (retry
        // only idempotent reads, or accept that a retried conversion is
        // metered again).
        services.AddHttpClient<HayaiClient>(client =>
        {
            client.Timeout = TimeSpan.FromSeconds(30);
        });

        return services;
    }
}
