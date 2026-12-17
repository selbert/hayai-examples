/** Mock-HTTP tests: no live Hayai, no real credentials (placeholders). */
import assert from 'node:assert/strict';
import { createServer, IncomingMessage, ServerResponse } from 'node:http';
import { test } from 'node:test';
import { HayaiError, HayaiService } from '../src/hayai.service';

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
  res.end(JSON.stringify({ access_token: 'test-jwt', expires_in: 300 }));
};

test('token exchange has no client secret and Bearer is sent', async () => {
  let tokenBody = '';
  let authorization = '';
  await withServers(
    (req, res, body) => { tokenBody = body; tokenOk(req, res, body); },
    (req, res) => {
      authorization = req.headers.authorization ?? '';
      res.end('[{"id":"UBL_2_1"}]');
    },
    async (service) => { await service.formats(); },
  );
  assert.ok(!tokenBody.includes('client_secret'));
  assert.ok(tokenBody.includes('grant_type=client_credentials'));
  assert.equal(authorization, 'Bearer test-jwt');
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
