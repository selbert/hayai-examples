using HayaiExample;

var builder = WebApplication.CreateBuilder(args);

// Configuration comes only from the environment (see HayaiOptions).
// AddHayaiClient registers the typed client and the
// Duende.AccessTokenManagement token exchange (no client secret; the
// app password is exchanged as username/password parameters).
builder.Services.AddHayaiClient(HayaiOptions.FromEnvironment());

var app = builder.Build();

// Demo endpoints proxying to Hayai. No auth of their own: local example
// only, anyone who can reach them can spend your Hayai quota. Status,
// body and diagnostics pass through unchanged: a 422 is information,
// not a generic failure.
static async Task<IResult> Proxy(Func<Task<HayaiResponse>> call)
{
    try
    {
        var upstream = await call();
        return Results.Content(upstream.Body, upstream.ContentType ?? "application/json",
            statusCode: upstream.Status);
    }
    catch (HayaiException ex)
    {
        return Results.Content(ex.Body, "application/json", statusCode: ex.Status);
    }
}

static async Task<byte[]> Body(HttpRequest request)
{
    using var buffer = new MemoryStream();
    await request.Body.CopyToAsync(buffer);
    return buffer.ToArray();
}

app.MapGet("/example/formats", (HayaiClient hayai, CancellationToken ct) =>
    Proxy(() => hayai.FormatsAsync(ct)));
app.MapPost("/example/detect", async (HttpRequest request, HayaiClient hayai, CancellationToken ct) =>
    await Proxy(async () => await hayai.DetectAsync(await Body(request), ct)));
app.MapPost("/example/validate", async (HttpRequest request, HayaiClient hayai, CancellationToken ct) =>
    await Proxy(async () => await hayai.ValidateAsync(await Body(request), ct)));
app.MapPost("/example/parse", async (HttpRequest request, HayaiClient hayai, CancellationToken ct) =>
    await Proxy(async () => await hayai.ParseAsync(await Body(request), ct)));
app.MapPost("/example/preflight", async (
    HttpRequest request, string targetFormat, HayaiClient hayai, CancellationToken ct) =>
    await Proxy(async () => await hayai.PreflightAsync(await Body(request), targetFormat, ct)));
app.MapPost("/example/convert", async (
    HttpRequest request, string targetFormat, bool? failOnValidationError,
    HayaiClient hayai, CancellationToken ct) =>
    await Proxy(async () => await hayai.ConvertDetailedAsync(
        await Body(request), targetFormat, failOnValidationError ?? true, ct)));

app.Run("http://localhost:8080");
