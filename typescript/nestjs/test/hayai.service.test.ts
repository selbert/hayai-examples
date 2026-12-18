/** Mock-HTTP tests: no live Hayai, no real credentials (placeholders). */
import assert from 'node:assert/strict';
import { createServer, IncomingMessage, ServerResponse } from 'node:http';
import { test } from 'node:test';
import { HayaiError, HayaiService } from '../src/hayai.service.js';

type Handler = (req: IncomingMessage, res: ServerResponse, body: string) => void;

async function withServers(
  tokenHandler: Handler,
  apiHandler: Handler,
  run: (service: HayaiService) => Promise<void>,
): Promise<void> {
  const listen = (handler: Handler) => new Promise<{ url: string; close: () => void }>(
    (resolve) => {
      const server = createServer((req, res) => {
        let body = '';
        req.on('data', (chunk) => { body += chunk; });
        req.on('end', () => handler(req, res, body));
      });
      server.listen(0, '127.0.0.1', () => {
        const address = server.address() as { port: number };
        resolve({ url: `http://127.0.0.1:${address.port}`, close: () => server.close() });
      });
    });
  const token = await listen(tokenHandler);
  const api = await listen(apiHandler);
  try {
    await run(new HayaiService({
      clientId: '<client-id-placeholder>',
      serviceAccount: '<service-account-placeholder>',
      appPassword: '<app-password-placeholder>',
      apiUrl: api.url,
      tokenUrl: `${token.url}/token`,
      scopes: 'hayai:detect hayai:convert',
    }));
  } finally {
    token.close();
    api.close();
  }
}

const tokenOk: Handler = (_req, res) => {
  res.setHeader('content-type', 'application/json');
  // token_type is required by RFC 6749 and openid-client; the real
  // token endpoint returns it, so the mock must too.
  res.end(JSON.stringify({ access_token: 'test-jwt', token_type: 'Bearer', expires_in: 300 }));
};

test('token exchange sends the exact form, no client secret, Bearer is sent', async () => {
  let tokenBody = '';
  let tokenContentType = '';
  let authorization = '';
  await withServers(
    (req, res, body) => {
      tokenBody = body;
      tokenContentType = req.headers['content-type'] ?? '';
      tokenOk(req, res, body);
    },
    (req, res) => {
      authorization = req.headers.authorization ?? '';
      res.end('[{"id":"UBL_2_1"}]');
    },
    async (service) => { await service.formats(); },
  );
  assert.match(tokenContentType, /^application\/x-www-form-urlencoded/);
  // Exactly these five fields: grant_type and client_id come from
  // openid-client (None() client authentication), username, password
  // and scope are the Hayai service-account parameters. In particular
  // there is no client_secret.
  assert.deepEqual(Object.fromEntries(new URLSearchParams(tokenBody)), {
    grant_type: 'client_credentials',
    client_id: '<client-id-placeholder>',
    username: '<service-account-placeholder>',
    password: '<app-password-placeholder>',
    scope: 'hayai:detect hayai:convert',
  });
  assert.equal(authorization, 'Bearer test-jwt');
});

test('cached token is reused until shortly before expiry', async () => {
  let tokenCalls = 0;
  await withServers(
    (req, res, body) => { tokenCalls++; tokenOk(req, res, body); },
    (_req, res) => { res.end('[]'); },
    async (service) => {
      await service.formats();
      await service.formats();
    },
  );
  assert.equal(tokenCalls, 1);
});

test('OAuth token error surfaces status and body as HayaiError', async () => {
  await withServers(
    (_req, res) => {
      res.statusCode = 400;
      res.setHeader('content-type', 'application/json');
      res.end(JSON.stringify({
        error: 'invalid_grant',
        error_description: 'app password refused',
      }));
    },
    (_req, res) => { res.end('{}'); },
    async (service) => {
      await assert.rejects(service.formats(), (error: unknown) => {
        assert.ok(error instanceof HayaiError);
        assert.equal(error.status, 400);
        assert.equal(error.errorCode, 'invalid_grant');
        assert.deepEqual(JSON.parse(error.body), {
          error: 'invalid_grant',
          error_description: 'app password refused',
        });
        return true;
      });
    },
  );
});

test('non-JSON token error surfaces status and raw body as HayaiError', async () => {
  await withServers(
    (_req, res) => {
      res.statusCode = 500;
      res.setHeader('content-type', 'text/html');
      res.end('<html>proxy error</html>');
    },
    (_req, res) => { res.end('{}'); },
    async (service) => {
      await assert.rejects(service.formats(), (error: unknown) => {
        assert.ok(error instanceof HayaiError);
        assert.equal(error.status, 500);
        assert.equal(error.body, '<html>proxy error</html>');
        return true;
      });
    },
  );
});

test('clear-text non-loopback token URL is refused before any request', async () => {
  const service = new HayaiService({
    clientId: '<client-id-placeholder>',
    serviceAccount: '<service-account-placeholder>',
    appPassword: '<app-password-placeholder>',
    apiUrl: 'https://app.hayai.ch',
    tokenUrl: 'http://auth.example.invalid/token',
    scopes: 'hayai:detect',
  });
  await assert.rejects(service.formats(), (error: unknown) => {
    assert.ok(error instanceof HayaiError);
    assert.equal(error.status, 502);
    assert.equal(error.errorCode, 'TOKEN_REQUEST_FAILED');
    return true;
  });
});

test('401 refreshes the token exactly once', async () => {
  let tokenCalls = 0;
  let apiCalls = 0;
  await withServers(
    (req, res, body) => { tokenCalls++; tokenOk(req, res, body); },
    (_req, res) => {
      apiCalls++;
      res.statusCode = apiCalls === 1 ? 401 : 200;
      res.end('{}');
    },
    async (service) => { await service.detect(Buffer.from('<Invoice/>')); },
  );
  assert.equal(tokenCalls, 2);
  assert.equal(apiCalls, 2);
});

test('422 diagnostics and LOSS_* warnings surface', async () => {
  await withServers(tokenOk, (_req, res) => {
    res.statusCode = 422;
    res.setHeader('content-type', 'application/json');
    res.end(JSON.stringify({
      status: 422,
      errorCode: 'VALIDATION_FAILED',
      message: 'refused',
      diagnostics: [{ code: 'LOSS_ATTACHMENT', severity: 'ERROR' }],
    }));
  }, async (service) => {
    await assert.rejects(
      service.convertDetailed(Buffer.from('<Invoice/>'), 'UBL_2_1'),
      (error: unknown) => error instanceof HayaiError
        && error.status === 422
        && (error.diagnostics[0] as { code: string }).code === 'LOSS_ATTACHMENT',
    );
  });
});
