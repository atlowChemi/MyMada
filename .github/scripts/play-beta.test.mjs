import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { createHash } from 'node:crypto';
import { release, validateBuild } from './play-beta.mjs';

test('only explicit publishing can submit a MyMada edit', async (t) => {
  const mocked = t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected request'));
  for (const op of ['build-beta', 'publish-beta'])
    assert.equal(validateBuild(op, '12834', '4.0.0-beta.9'), '4.0.0');
  for (const op of ['validate-admin', 'publish-admin'])
    assert.equal(validateBuild(op, '14', '2.1'), '2.1');
  for (const op of ['validate-beta', 'inspect', 'build-admin'])
    assert.throws(() => validateBuild(op, '12831', '4.0.0-beta.8'), /operation/);
  assert.throws(() => validateBuild('build-beta', '0', '4.0.0-beta.8'), /version code/);
  assert.throws(() => validateBuild('build-beta', '12831', '2.1'), /version name/);
  await assert.rejects(release('fixture', 'build-beta', '12831', '4.0.0-beta.8', ''), /operation/);
  assert.equal(mocked.mock.callCount(), 0);
});

test('rejects invalid release inputs and missing auth before network or file access', async (t) => {
  const mocked = t.mock.method(globalThis, 'fetch', () => assert.fail('unexpected request'));
  for (const args of [
    ['fixture', 'production', '12828', '4.0.0-beta.5'],
    ['fixture', 'publish-beta', '0', '4.0.0-beta.5'],
    ['fixture', 'publish-beta', '2100000001', '4.0.0-beta.5'],
    ['fixture', 'publish-beta', '12828; command', '4.0.0-beta.5'],
    ['fixture', 'publish-beta', '12828', '4.0.0'],
    ['fixture', 'publish-admin', '13', '4.0.0-beta.5'],
    ['fixture', 'publish-production', '13', '2.0'],
    ['', 'validate-beta', '12828', '4.0.0-beta.5'],
  ])
    await assert.rejects(release(...args, '/nonexistent'));
  assert.equal(mocked.mock.callCount(), 0);
});

for (const scenario of ['validate', 'publish', 'pending', 'missing-symbols', 'commit-unknown']) {
  test(`Admin internal release: ${scenario}`, async (t) => {
    const dir = mkdtempSync(`${tmpdir()}/play-admin-`);
    t.after(() => rmSync(dir, { recursive: true, force: true }));
    const bundle = Buffer.from('Admin bundle');
    const symbols = Buffer.from('private symbols');
    writeFileSync(`${dir}/app.aab`, bundle);
    writeFileSync(`${dir}/native.zip`, symbols);
    const events = [];
    t.mock.method(globalThis, 'fetch', async (url, options) => {
      const path = new URL(url).pathname;
      assert.match(path, /\/applications\/atlow\.mymadaadmin\/edits(\/|$)/);
      if (path.endsWith('/edits')) return Response.json({ id: '987' });
      if (options.method === 'DELETE') {
        events.push('delete');
        return new Response(null, { status: 204 });
      }
      if (path.endsWith('/tracks'))
        return Response.json({
          tracks: [
            { track: 'beta' },
            { track: 'production' },
            {
              track: 'internal',
              releases: [
                { versionCodes: ['11'], status: scenario === 'pending' ? 'draft' : 'completed' },
              ],
            },
          ],
        });
      if (options.method === 'GET') return Response.json({ bundles: [{ versionCode: 12 }] });
      if (path.endsWith('/bundles')) {
        events.push('bundle');
        assert.deepEqual(options.body, bundle);
        return Response.json({
          versionCode: 13,
          sha256: createHash('sha256').update(bundle).digest('hex'),
        });
      }
      if (path.endsWith('/apks/13/deobfuscationFiles/nativeCode')) {
        events.push('symbols');
        assert.deepEqual(options.body, symbols);
        return Response.json(
          scenario === 'missing-symbols' ? {} : { deobfuscationFile: { symbolType: 'nativeCode' } },
        );
      }
      if (path.endsWith('/tracks/internal')) {
        events.push('internal');
        const target = JSON.parse(options.body);
        assert.equal(target.track, 'internal');
        assert.deepEqual(target.releases[0].versionCodes, ['13']);
        assert.deepEqual(target.releases[0].releaseNotes, [
          { language: 'iw-IL', text: 'בדיקה' },
          ...(scenario === 'publish' ? [{ language: 'en-US', text: 'Testing' }] : []),
        ]);
        return Response.json(target);
      }
      if (path.endsWith(':validate')) {
        events.push('validate');
        return Response.json({});
      }
      if (path.endsWith(':commit')) {
        events.push('commit');
        if (scenario === 'commit-unknown') throw new Error('lost response');
        return Response.json({});
      }
      assert.fail(`Unexpected request ${path}`);
    });
    const operation = scenario === 'validate' ? 'validate-admin' : 'publish-admin';
    const run = release('fixture', operation, '13', '2.0', `${dir}/app.aab`, {
      symbolsPath: `${dir}/native.zip`,
      hebrewNotes: 'בדיקה',
      notes: scenario === 'publish' ? 'Testing' : '',
    });
    if (['validate', 'publish'].includes(scenario))
      assert.equal((await run).committed, scenario === 'publish');
    else await assert.rejects(run, /pending|symbols not confirmed|lost response/);
    const valid = ['bundle', 'symbols', 'internal', 'validate'];
    assert.deepEqual(
      events,
      {
        pending: ['delete'],
        'missing-symbols': ['bundle', 'symbols', 'delete'],
        validate: [...valid, 'delete'],
        publish: [...valid, 'commit'],
        'commit-unknown': [...valid, 'commit'],
      }[scenario],
    );
  });
}

for (const scenario of [
  'validate',
  'publish',
  'used-code',
  'pending-beta',
  'upload-denied',
  'wrong-digest',
  'wrong-code',
  'validation-denied',
  'in-review',
  'auto-in-review',
  'expired-in-review',
  'manual-in-review',
  'commit-unknown',
  'already-committed',
  'missing-commit',
  'other-draft',
  'missing-native',
  'crashlytics-native',
  'crashlytics-mapping',
  'retry-mapping',
  'retry-commit',
]) {
  test(`beta transaction: ${scenario}`, async (t) => {
    const directory = mkdtempSync(`${tmpdir()}/play-beta-test-`);
    t.after(() => rmSync(directory, { recursive: true, force: true }));
    const bundle = Buffer.from('signed candidate fixture');
    const bundlePath = `${directory}/candidate.aab`;
    writeFileSync(bundlePath, bundle);
    const symbolsPath = `${directory}/native.zip`;
    writeFileSync(symbolsPath, 'symbols');
    const digest = createHash('sha256').update(bundle).digest('hex');
    const originalProduction = {
      track: 'production',
      releases: [{ name: '3.5.7', versionCodes: ['12822'], status: 'completed' }],
    };
    let betaWrite;
    if (scenario === 'other-draft') originalProduction.releases[0].status = 'draft';
    const mocked = t.mock.method(globalThis, 'fetch', async (url, options) => {
      assert.equal(options.headers.Authorization, 'Bearer fixture');
      const path = new URL(url).pathname;
      if (path.endsWith('/edits')) return Response.json({ id: '123' });
      if (options.method === 'DELETE')
        return new Response(null, { status: scenario === 'expired-in-review' ? 404 : 204 });
      if (path.endsWith('/tracks'))
        return Response.json({
          tracks: [
            originalProduction,
            {
              track: 'internal',
              releases: [
                {
                  versionCodes: [scenario === 'already-committed' ? '12828' : '12827'],
                  status: scenario === 'pending-beta' ? 'draft' : 'completed',
                },
              ],
            },
          ],
        });
      if (path.endsWith('/bundles') && options.method === 'GET')
        return Response.json({
          bundles: [
            {
              versionCode: ['used-code', 'already-committed'].includes(scenario) ? 12828 : 12827,
              sha256: scenario === 'already-committed' ? digest : 'other',
            },
          ],
        });
      if (path.endsWith('/apks')) return Response.json({ apks: [] });
      if (path.endsWith('/apks/12828/deobfuscationFiles/nativeCode')) {
        assert.equal(options.body.toString(), 'symbols');
        return Response.json(
          scenario === 'missing-native' ? {} : { deobfuscationFile: { symbolType: 'nativeCode' } },
        );
      }
      if (path.includes('/upload/')) {
        assert.deepEqual(options.body, bundle);
        if (scenario === 'upload-denied') return new Response('wrong upload key', { status: 403 });
        return Response.json({
          versionCode: scenario === 'wrong-code' ? 12829 : 12828,
          sha256: scenario === 'wrong-digest' ? 'bad' : digest,
        });
      }
      if (path.endsWith('/tracks/internal')) {
        assert.equal(options.method, 'PUT');
        betaWrite = JSON.parse(options.body);
        assert.equal(betaWrite.track, 'internal');
        assert.equal(betaWrite.releases[0].name, '4.0.0-beta.5');
        assert.deepEqual(betaWrite.releases[0].versionCodes, ['12828']);
        assert.equal(betaWrite.releases[0].status, 'completed');
        assert.deepEqual(betaWrite.releases[0].releaseNotes, [
          { language: 'iw-IL', text: 'בדיקה' },
          { language: 'en-US', text: 'Testing' },
        ]);
        return Response.json(betaWrite);
      }
      if (path.endsWith(':validate')) {
        assert.equal(new URL(url).search, '');
        return scenario === 'validation-denied'
          ? new Response('invalid release', { status: 400 })
          : Response.json({ id: '123' });
      }
      if (path.endsWith(':commit')) {
        assert.equal(new URL(url).searchParams.has('changesNotSentForReview'), false);
        assert.equal(
          new URL(url).searchParams.get('changesInReviewBehavior'),
          'ERROR_IF_IN_REVIEW',
        );
        assert.ok(betaWrite);
        if (scenario === 'in-review')
          return new Response('Changes already in review', { status: 400 });
        if (scenario.endsWith('-in-review'))
          return Response.json(
            {
              error: {
                details: [
                  {
                    '@type': 'type.googleapis.com/google.rpc.ErrorInfo',
                    domain: 'googleapis.com',
                    reason: 'CHANGES_ALREADY_IN_REVIEW',
                  },
                ],
              },
            },
            { status: 400 },
          );
        if (scenario === 'commit-unknown') throw new Error('connection lost after commit request');
        return Response.json({ id: '123' });
      }
      assert.fail(`Unexpected request ${options.method} ${path}`);
    });
    const operation = scenario === 'validate' ? 'validate-beta' : 'publish-beta';
    const stages = [];
    const uploads = [];
    const confirmed = [{ stage: 'crashlytics-mapping', sha256: 'other' }];
    if (scenario === 'missing-commit') confirmed.push({ stage: 'play-committed', sha256: digest });
    if (scenario.startsWith('retry-'))
      confirmed.push({ stage: 'crashlytics-native', sha256: digest });
    if (scenario === 'retry-commit')
      confirmed.push({ stage: 'crashlytics-mapping', sha256: digest });
    const result = release('fixture', operation, '12828', '4.0.0-beta.5', bundlePath, {
      automatic: scenario !== 'manual-in-review',
      notes: 'Testing',
      hebrewNotes: 'בדיקה',
      symbolsPath,
      confirmed,
      record: ({ stage }) => stages.push(stage),
      uploadCrashlytics(stage) {
        assert.ok(stages.includes('play-validated'));
        uploads.push(stage);
        if (scenario === stage) throw new Error(stage);
      },
    });
    const success = ['publish', 'retry-mapping', 'retry-commit'].includes(scenario);
    if (scenario === 'already-committed')
      assert.equal((await result).reviewSubmission, 'already-on-beta');
    else if (['auto-in-review', 'expired-in-review'].includes(scenario)) {
      const deferred = await result;
      assert.equal(deferred.committed, false);
      assert.equal(deferred.reviewSubmission, 'deferred');
      assert.equal(stages.at(-1), 'review-deferred');
      assert.ok(!stages.includes('play-committed'));
    } else if (scenario === 'validate' || success)
      assert.deepEqual(await result, {
        operation,
        packageName: 'atlow.chemi.mymada',
        nativeSymbols: 'uploaded',
        track: 'internal',
        versionCode: '12828',
        versionName: '4.0.0',
        releaseName: '4.0.0-beta.5',
        sha256: digest,
        committed: success,
        reviewSubmission: success ? 'submitted-automatically' : 'not-committed',
      });
    else await assert.rejects(result);
    const commit = success || scenario.endsWith('in-review') || scenario === 'commit-unknown';
    const both = ['crashlytics-native', 'crashlytics-mapping'];
    assert.deepEqual(
      uploads,
      {
        'retry-mapping': [both[1]],
        'retry-commit': [],
        'crashlytics-native': [both[0]],
        'crashlytics-mapping': both,
      }[scenario] ?? (commit ? both : []),
    );
    if (scenario === 'crashlytics-mapping')
      assert.deepEqual(stages, [
        'play-bundle',
        'play-native',
        'play-validated',
        'crashlytics-native',
      ]);
    const calls = mocked.mock.calls.map(({ arguments: [url, options] }) => ({
      url,
      method: options.method,
    }));
    assert.ok(calls.every((c) => !c.url.includes('/tracks/production')));
    assert.deepEqual(originalProduction.releases[0].versionCodes, ['12822']);
    assert.equal(
      calls.filter((c) => new URL(c.url).pathname.endsWith(':commit')).length,
      commit ? 1 : 0,
    );
    if (scenario === 'validation-denied')
      assert.ok(calls.every((c) => !new URL(c.url).pathname.endsWith(':commit')));
    assert.equal(
      calls.filter((c) => c.method === 'DELETE').length,
      commit && !stages.includes('review-deferred') ? 0 : 1,
    );
    if (['used-code', 'pending-beta', 'already-committed', 'other-draft'].includes(scenario))
      assert.ok(calls.every((c) => !c.url.includes('/upload/')));
  });
}
