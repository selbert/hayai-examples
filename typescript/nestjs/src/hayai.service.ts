import { Injectable } from '@nestjs/common';
import * as client from 'openid-client';

/**
 * Hayai machine client. Authentication: the per-tenant service-account
 * username and app password are exchanged for a short-lived Bearer JWT
 * (OAuth2 client_credentials grant) via openid-client. There is
 * deliberately NO provider client secret and NO raw X-Api-Key header;
 * customers never receive a client secret. openid-client v6 is
 * ESM-only, so this example is ESM throughout (`"type": "module"`,
 * NodeNext resolution, `.js` import specifiers); the document calls
 * still use the global fetch (Node 20+), so the same service works in
 * plain Node without NestJS.
 */
export interface HayaiSettings {
  clientId: string;
  serviceAccount: string;
  appPassword: string; // secret: inject from your secret store, never commit
  apiUrl: string;
  tokenUrl: string;
  scopes: string;
}

export function settingsFromEnv(env: NodeJS.ProcessEnv = process.env): HayaiSettings {
  const missing = ['HAYAI_CLIENT_ID', 'HAYAI_SERVICE_ACCOUNT', 'HAYAI_APP_PASSWORD']
    .filter((name) => !env[name]);
  if (missing.length > 0) {
    // Fail closed at startup, not on the first document.
    throw new Error(`missing required environment variables: ${missing.join(', ')}`);
  }
  // HAYAI_SCOPES is comma-separated in the shared example contract;
  // the token endpoint wants space-separated scopes.
  const scopes = (env.HAYAI_SCOPES ?? '').split(/[,\s]+/).filter(Boolean).join(' ');
  return {
    clientId: env.HAYAI_CLIENT_ID as string,
    serviceAccount: env.HAYAI_SERVICE_ACCOUNT as string,
    appPassword: env.HAYAI_APP_PASSWORD as string,
    apiUrl: (env.HAYAI_API_URL ?? 'https://app.hayai.ch').replace(/\/$/, ''),
    tokenUrl: env.HAYAI_TOKEN_URL ?? 'https://auth.hayai.ch/application/o/token/',
    scopes: scopes || 'hayai:detect hayai:validate hayai:parse hayai:convert',
  };
}

/** A non-2xx Hayai response, surfaced unchanged. 401/403 =
 * authentication/scope, 413 = payload limits, 422 = strict validation
 * refused the document; `diagnostics` (including LOSS_* warnings) must
 * never be swallowed. */
export class HayaiError extends Error {
  constructor(
    readonly status: number,
    readonly body: string,
    readonly errorCode?: string,
    readonly diagnostics: unknown[] = [],
    cause?: unknown,
  ) {
    super(
      `Hayai returned ${status} (${errorCode ?? 'no error code'}): ${body.slice(0, 500)}`,
      cause === undefined ? undefined : { cause },
    );
  }
}

export interface HayaiResponse {
  status: number;
  body: string;
  contentType: string | null;
}

/**
 * Build the openid-client configuration from the configured token
 * endpoint, without discovery. The shared example contract provides a
 * token URL, not an issuer identifier, and the issuer cannot be derived
 * from the token URL (Authentik issuers contain the provider slug), so
 * discovery would need a new configuration variable and an extra
 * request that can fail before the grant even starts. The manual
 * Configuration states exactly what this grant needs: the token
 * endpoint, the client id, and `None()` client authentication (no
 * client secret; the app password is the credential). `issuer` is the
 * token URL's origin as an identifier only: nothing here discovers
 * metadata or validates an id_token, so it is never compared against
 * anything. If you later need id_token validation, switch to
 * `client.discovery()` with the real issuer identifier.
 */
function tokenClientConfiguration(settings: HayaiSettings): client.Configuration {
  let tokenUrl: URL;
  try {
    tokenUrl = new URL(settings.tokenUrl);
  } catch {
    // Fail closed at startup, not on the first document.
    throw new Error(`HAYAI_TOKEN_URL is not a valid URL: ${settings.tokenUrl}`);
  }
  const config = new client.Configuration(
    {
      issuer: tokenUrl.origin,
      token_endpoint: tokenUrl.href,
      grant_types_supported: ['client_credentials'],
      token_endpoint_auth_methods_supported: ['none'],
    },
    settings.clientId,
    undefined,
    // No provider client secret exists to send: None() puts only the
    // client_id in the form body.
    client.None(),
  );
  config.timeout = 30; // seconds; same bound the document calls use
  if (tokenUrl.protocol === 'http:'
      && ['localhost', '127.0.0.1', '::1', '[::1]'].includes(tokenUrl.hostname)) {
    // openid-client is HTTPS-only by default. Relax that only for a
    // loopback token endpoint (local development and the mock tests);
    // a non-loopback http:// token URL stays refused, so the app
    // password is never sent in clear text by accident.
    client.allowInsecureRequests(config);
  }
  return config;
}

/**
 * Surface a token-endpoint failure as a HayaiError with its HTTP status
 * and body, instead of leaking openid-client error types to callers:
 * an OAuth error body keeps its status and JSON, a non-conform response
 * (for example an HTML 500 from a proxy) keeps its status and raw body,
 * and a failure with no HTTP response at all (timeout, TLS, refused
 * clear-text endpoint) becomes a 502. The library error stays available
 * as `cause`.
 */
async function tokenError(error: unknown): Promise<HayaiError> {
  if (error instanceof client.ResponseBodyError) {
    return new HayaiError(error.status, JSON.stringify(error.cause), error.error, [], error);
  }
  if (error instanceof client.WWWAuthenticateChallengeError) {
    return new HayaiError(
      error.status, JSON.stringify({ wwwAuthenticate: error.cause }), undefined, [], error);
  }
  const cause = error instanceof Error ? error.cause : undefined;
  if (cause instanceof Response) {
    const body = cause.bodyUsed ? '' : await cause.text().catch(() => '');
    return new HayaiError(cause.status, body, undefined, [], error);
  }
  const message = error instanceof Error ? error.message : String(error);
  return new HayaiError(
    502,
    JSON.stringify({ errorCode: 'TOKEN_REQUEST_FAILED', message }),
    'TOKEN_REQUEST_FAILED',
    [],
    error,
  );
}

@Injectable()
export class HayaiService {
  private token: string | null = null;
  private tokenExpiresAt = 0;
  private readonly tokenClient: client.Configuration;

  constructor(private readonly settings: HayaiSettings = settingsFromEnv()) {
    this.tokenClient = tokenClientConfiguration(settings);
  }

  private async accessToken(forceRefresh = false): Promise<string> {
    // Cache until shortly before expiry; re-exchanging the app password
    // IS the refresh (this grant has no refresh token).
    if (!forceRefresh && this.token && Date.now() < this.tokenExpiresAt - 30_000) {
      return this.token;
    }
    let payload: client.TokenEndpointResponse;
    try {
      // openid-client adds grant_type=client_credentials and, through
      // None(), client_id; username/password/scope are the Hayai
      // service-account parameters. Deliberately no client_secret.
      payload = await client.clientCredentialsGrant(this.tokenClient, {
        username: this.settings.serviceAccount,
        password: this.settings.appPassword,
        scope: this.settings.scopes,
      });
    } catch (error) {
      throw await tokenError(error);
    }
    this.token = payload.access_token;
    this.tokenExpiresAt = Date.now() + (payload.expires_in ?? 300) * 1000;
    return this.token;
  }

  private async request(path: string, init: RequestInit = {}): Promise<HayaiResponse> {
    let response: Response | undefined;
    for (let attempt = 0; attempt < 2; attempt++) {
      // Refresh once on 401, never loop.
      const token = await this.accessToken(attempt === 1);
      response = await fetch(`${this.settings.apiUrl}${path}`, {
        ...init,
        headers: { ...(init.headers as Record<string, string>), authorization: `Bearer ${token}` },
        signal: AbortSignal.timeout(30_000),
      });
      if (response.status !== 401 || attempt === 1) break;
    }
    const body = await (response as Response).text();
    if ((response as Response).status >= 400) {
      let errorCode: string | undefined;
      let diagnostics: unknown[] = [];
      try {
        const parsed = JSON.parse(body) as { errorCode?: string; diagnostics?: unknown[] };
        errorCode = parsed.errorCode;
        diagnostics = parsed.diagnostics ?? [];
      } catch { /* non-JSON error body: surface it raw */ }
      throw new HayaiError((response as Response).status, body, errorCode, diagnostics);
    }
    return {
      status: (response as Response).status,
      body,
      contentType: (response as Response).headers.get('content-type'),
    };
  }

  formats(): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/formats');
  }
  detect(document: Buffer): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/detect', { method: 'POST', body: document });
  }
  validate(document: Buffer): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/validate', { method: 'POST', body: document });
  }
  parse(document: Buffer): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/parse', { method: 'POST', body: document });
  }
  /** Ask whether strict conversion would succeed, without converting. */
  preflight(document: Buffer, targetFormat: string): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/preflight', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ content: document.toString('utf-8'), targetFormat }),
    });
  }
  /** Detailed conversion: diagnostics/LOSS_* warnings stay visible.
   * Strict is the default; best-effort is an explicit opt-in and may be
   * refused with 403 by deployments that lock it. */
  convertDetailed(
    document: Buffer,
    targetFormat: string,
    failOnValidationError = true,
  ): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/convert/detailed', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        content: document.toString('utf-8'),
        targetFormat,
        failOnValidationError,
      }),
    });
  }
  /** One bounded batch; each item reports its own outcome. */
  convertBatch(documents: Buffer[], targetFormat: string): Promise<HayaiResponse> {
    return this.request('/api/v1/documents/convert/batch', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        items: documents.map((doc, i) => ({
          clientReference: `item-${i + 1}`,
          content: doc.toString('utf-8'),
          targetFormat,
        })),
      }),
    });
  }
}
