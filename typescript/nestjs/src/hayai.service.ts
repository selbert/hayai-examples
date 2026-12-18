import { Injectable } from '@nestjs/common';

/**
 * Hayai machine client. Authentication: the per-tenant service-account
 * username and app password are exchanged for a short-lived Bearer JWT
 * (OAuth2 client_credentials grant). There is deliberately NO provider
 * client secret and NO raw X-Api-Key header; customers never receive a
 * client secret. Uses the global fetch (Node 20+), so the same service
 * works in plain Node without NestJS.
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
  ) {
    super(`Hayai returned ${status} (${errorCode ?? 'no error code'}): ${body.slice(0, 500)}`);
  }
}

export interface HayaiResponse {
  status: number;
  body: string;
  contentType: string | null;
}

@Injectable()
export class HayaiService {
  private token: string | null = null;
  private tokenExpiresAt = 0;

  constructor(private readonly settings: HayaiSettings = settingsFromEnv()) {}

  private async accessToken(forceRefresh = false): Promise<string> {
    // Cache until shortly before expiry; re-exchanging the app password
    // IS the refresh (this grant has no refresh token).
    if (!forceRefresh && this.token && Date.now() < this.tokenExpiresAt - 30_000) {
      return this.token;
    }
    const response = await fetch(this.settings.tokenUrl, {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'client_credentials',
        client_id: this.settings.clientId,
        username: this.settings.serviceAccount,
        password: this.settings.appPassword,
        scope: this.settings.scopes,
        // deliberately no client_secret
      }),
      signal: AbortSignal.timeout(30_000),
    });
    const body = await response.text();
    if (!response.ok) throw new HayaiError(response.status, body);
    const payload = JSON.parse(body) as { access_token: string; expires_in?: number };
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
