// Measures local workerd, not Cloudflare's deployed CPU billing.
import assert from 'node:assert/strict';
import { gzipSync } from 'node:zlib';
import { writeFile } from 'node:fs/promises';
import { build } from 'esbuild';
import { Miniflare, Response as MFResponse } from 'miniflare';
import { generateKeyPair, exportSPKI, exportJWK, SignJWT } from 'jose';
const { publicKey, privateKey } = await generateKeyPair('RS256');
const second = await generateKeyPair('RS256');
const pem = await exportSPKI(publicKey);
const jwk = { ...(await exportJWK(publicKey)), kid: 'one', alg: 'RS256', use: 'sig' };
const secondJwk = { ...(await exportJWK(second.publicKey)), kid: 'two', alg: 'RS256', use: 'sig' };
const now = Math.floor(Date.now() / 1000);
const claims = {
  sub: 'alice',
  iss: 'https://securetoken.google.com/test',
  aud: 'test',
  iat: now,
  auth_time: now,
  exp: now + 3600,
};
const sign = (changes = {}, key = privateKey, kid = 'one') =>
  new SignJWT({ ...claims, ...changes }).setProtectedHeader({ alg: 'RS256', kid }).sign(key);
const tokens = await Promise.all(Array.from({ length: 100 }, (_, i) => sign({ sub: `user-${i}` })));
const missing = { ...claims };
delete missing.exp;
const invalid = [
  await sign({ exp: now - 1 }),
  await sign({ aud: 'wrong' }),
  await sign({ iss: 'https://attacker' }),
  await sign({ nbf: now + 3600 }),
  await sign({ iat: now + 3600 }),
  await sign({ auth_time: now + 3600 }),
  await sign({ sub: '*' }),
  await sign({}, second.privateKey),
  await new SignJWT(missing).setProtectedHeader({ alg: 'RS256', kid: 'one' }).sign(privateKey),
  await new SignJWT(claims)
    .setProtectedHeader({ alg: 'HS256', kid: 'one' })
    .sign(new TextEncoder().encode('synthetic-secret-32-bytes-for-test')),
  'not-a-jwt',
];
const results = [];
for (const name of ['jose', 'fast'])
  for (const remote of [false, true]) {
    console.log(`Testing ${name}, remote=${remote}`);
    const built = await build({
      entryPoints: [`${name}.mjs`],
      bundle: true,
      write: false,
      minify: true,
      treeShaking: true,
      platform: name === 'fast' ? 'node' : 'browser',
      format: 'esm',
      target: 'es2024',
      define: { REMOTE: String(remote) },
      ...(name === 'fast'
        ? {
            banner: {
              js: "import {createRequire} from 'node:module';const require=createRequire(import.meta.url);",
            },
          }
        : {}),
    });
    const source = built.outputFiles[0].text;
    let keyRequests = 0;
    const worker = {
      name: 'bench',
      compatibilityDate: '2026-12-08',
      compatibilityFlags: name === 'fast' ? ['nodejs_compat'] : [],
      manifest: {
        mainModule: 'index.js',
        modules: { 'index.js': { type: 'esm', contents: source } },
      },
    };
    const mf = new Miniflare({
      workers: [
        {
          config: worker,
          dev: {
            outboundService: {
              type: 'fetcher',
              handler: async (request) => {
                assert.equal(request.url, 'https://keys.test/jwks');
                keyRequests++;
                return MFResponse.json({ keys: [jwk, secondJwk] });
              },
            },
          },
        },
      ],
    });
    try {
      await mf.ready;
      const request = async (values, iterations) => {
        const start = performance.now();
        const response = await mf.dispatchFetch('https://bench', {
          method: 'POST',
          headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ pem, tokens: values, iterations }),
        });
        assert.equal(response.status, 200, await response.clone().text());
        return { ms: performance.now() - start, outcomes: await response.json() };
      };
      const cold = await request([tokens[0]], 1);
      if (!cold.outcomes[0]) {
        results.push({
          name,
          remote,
          bytes: built.outputFiles[0].contents.length,
          gzipBytes: gzipSync(source).length,
          validTokenAccepted: false,
          nodejsCompat: name === 'fast',
        });
        continue;
      }
      assert.deepEqual(cold.outcomes, [true]);
      assert.deepEqual(
        (await request(invalid, 1)).outcomes,
        invalid.map(() => false),
      );
      if (remote)
        assert.deepEqual((await request([await sign({}, second.privateKey, 'two')], 1)).outcomes, [
          true,
        ]);
      const keyRequestsAfterChecks = keyRequests;
      await request(tokens, 2);
      const batches = [];
      for (let i = 0; i < 7; i++) {
        const result = await request(tokens, 10);
        assert.ok(result.outcomes.every(Boolean));
        batches.push(result.ms);
      }
      batches.sort((a, b) => a - b);
      results.push({
        name,
        remote,
        bytes: built.outputFiles[0].contents.length,
        gzipBytes: gzipSync(source).length,
        coldMs: cold.ms,
        median1000VerificationsMs: batches[3],
        batchesMs: batches,
        keyRequestsAfterChecks,
        extraKeyRequestsDuringWarmBench: keyRequests - keyRequestsAfterChecks,
        negativeCasesPassed: invalid.length,
        nodejsCompat: name === 'fast',
      });
      if (name === 'fast' && remote) {
        const noCompat = new Miniflare({
          workers: [{ config: { ...worker, compatibilityFlags: [] } }],
        });
        try {
          await noCompat.ready;
          console.log('fast without compat started');
        } catch {
          console.log('fast without nodejs_compat: startup rejected');
        } finally {
          await noCompat.dispose();
        }
      }
    } finally {
      await mf.dispose();
    }
  }
await writeFile('results.json', JSON.stringify(results, null, 2));
console.log(JSON.stringify(results, null, 2));
