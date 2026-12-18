namespace HayaiExample;

/// <summary>
/// Hayai machine-client configuration, bound from environment variables
/// (HAYAI_CLIENT_ID, HAYAI_SERVICE_ACCOUNT, HAYAI_APP_PASSWORD, optional
/// HAYAI_API_URL / HAYAI_SCOPES). The app password is a secret: inject it
/// from your secret store, never commit it.
/// </summary>
public sealed class HayaiOptions
{
    public required string ClientId { get; init; }
    public required string ServiceAccount { get; init; }
    public required string AppPassword { get; init; }
    public string ApiUrl { get; init; } = "https://app.hayai.ch";
    public string TokenUrl { get; init; } = "https://auth.hayai.ch/application/o/token/";
    public string Scopes { get; init; } = "hayai:detect hayai:validate hayai:parse hayai:convert";

    public static HayaiOptions FromEnvironment()
    {
        string[] required = ["HAYAI_CLIENT_ID", "HAYAI_SERVICE_ACCOUNT", "HAYAI_APP_PASSWORD"];
        var missing = required.Where(name => string.IsNullOrEmpty(Environment.GetEnvironmentVariable(name)));
        if (missing.Any())
        {
            // Fail closed at startup, not on the first document.
            throw new InvalidOperationException(
                $"missing required environment variables: {string.Join(", ", missing)}");
        }
        // HAYAI_SCOPES is comma-separated in the shared example contract;
        // the token endpoint wants space-separated scopes.
        var scopes = string.Join(" ",
            (Environment.GetEnvironmentVariable("HAYAI_SCOPES") ?? "")
                .Split([',', ' '], StringSplitOptions.RemoveEmptyEntries));
        return new HayaiOptions
        {
            ClientId = Environment.GetEnvironmentVariable("HAYAI_CLIENT_ID")!,
            ServiceAccount = Environment.GetEnvironmentVariable("HAYAI_SERVICE_ACCOUNT")!,
            AppPassword = Environment.GetEnvironmentVariable("HAYAI_APP_PASSWORD")!,
            ApiUrl = (Environment.GetEnvironmentVariable("HAYAI_API_URL") ?? "https://app.hayai.ch").TrimEnd('/'),
            TokenUrl = Environment.GetEnvironmentVariable("HAYAI_TOKEN_URL")
                ?? "https://auth.hayai.ch/application/o/token/",
            Scopes = scopes.Length > 0 ? scopes : "hayai:detect hayai:validate hayai:parse hayai:convert",
        };
    }
}
