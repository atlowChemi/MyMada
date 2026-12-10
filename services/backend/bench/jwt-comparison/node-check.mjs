// Node control: distinguish a Workers compatibility failure from bad fixtures.
import assert from 'node:assert/strict';
import { generateKeyPair, exportSPKI, exportJWK, SignJWT } from 'jose';
const { publicKey, privateKey } = await generateKeyPair('RS256');
const pem = await exportSPKI(publicKey);
const jwk = { ...(await exportJWK(publicKey)), kid: 'one', alg: 'RS256', use: 'sig' };
globalThis.fetch = async (request) => {
  assert.equal(typeof request === 'string' ? request : request.url, 'https://keys.test/jwks');
  return Response.json({ keys: [jwk] });
};
const now = Math.floor(Date.now() / 1000);
const claims = {
  sub: 'alice',
  iss: 'https://securetoken.google.com/test',
  aud: 'test',
  iat: now,
  auth_time: now,
  exp: now + 3600,
};
const tokens = await Promise.all(
  Array.from({ length: 100 }, (_, i) =>
    new SignJWT({ ...claims, sub: `user-${i}` })
      .setProtectedHeader({ alg: 'RS256', kid: 'one' })
      .sign(privateKey),
  ),
);
for (const name of ['jose', 'fast'])
  for (const remote of [false, true]) {
    globalThis.REMOTE = remote;
    const { default: worker } = await import(`./${name}.mjs?remote=${remote}`);
    const call = async (iterations) => {
      const request = new Request('https://bench', {
        method: 'POST',
        body: JSON.stringify({ pem, tokens, iterations }),
      });
      const start = performance.now();
      const response = await worker.fetch(request);
      const ms = performance.now() - start;
      assert.ok((await response.json()).every(Boolean));
      return ms;
    };
    await call(2);
    const batches = [];
    for (let i = 0; i < 7; i++) batches.push(await call(10));
    batches.sort((a, b) => a - b);
    console.log(
      JSON.stringify({
        runtime: process.version,
        name,
        remote,
        validTokenAccepted: true,
        median1000VerificationsMs: batches[3],
      }),
    );
  }
