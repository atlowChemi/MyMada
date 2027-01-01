import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { promote, verifyProducer, verifyRecord } from './play-promote.mjs';

test('only trusted master recovery can bridge a newer workflow SHA to the original beta', () => {
  const source = 'a'.repeat(40);
  const original = {
    event: 'workflow_run',
    path: '.github/workflows/android-auto.yml',
    head_repository: { id: 123 },
    head_branch: 'master',
    head_sha: source,
    status: 'completed',
  };
  const recovery = {
    ...original,
    event: 'workflow_dispatch',
    path: '.github/workflows/android-publish.yml',
    head_sha: 'b'.repeat(40),
  };
  const check = (producer, changes = {}) =>
    verifyProducer(producer, { originalRun: '42' }, source, 123, (id) => {
      assert.equal(id, '42');
      return { ...original, ...changes };
    });
  verifyProducer(original, {}, source, 123);
  check(recovery);
  assert.throws(() => verifyProducer(recovery, {}, source, 123));
  assert.throws(() => check(original));
  for (const change of [
    { head_sha: recovery.head_sha },
    { head_branch: 'feature' },
    { head_repository: { id: 456 } },
    { event: 'pull_request' },
    { path: 'other.yml' },
    { status: 'in_progress' },
  ])
    assert.throws(() => check(recovery, change));
});

const record = {
  source: 'c'.repeat(40),
  id: 123,
  tag: 'v4.0.0-beta.9',
  versionCode: '12834',
  versionName: '4.0.0',
  sha256: 'a'.repeat(64),
  digest: 'b'.repeat(64),
  apk: 'MyMada-12834.apk',
};

test('bind promotion to the original GitHub release, test tag and publisher evidence', () => {
  const { tag, source, id, apk, digest } = record;
  const receipts = [
    'play-bundle',
    'play-native',
    'play-validated',
    'crashlytics-native',
    'crashlytics-mapping',
    'play-committed',
  ].map((stage) => ({
    ...record,
    stage,
    releaseName: tag.slice(1),
    packageName: 'atlow.chemi.mymada',
  }));
  const checksum = createHash('sha256').update(`${digest}  ${apk}\n`).digest('hex');
  const assets = [
    { name: apk, digest: `sha256:${digest}` },
    { name: `${apk}.sha256`, digest: `sha256:${checksum}` },
  ];
  const release = { id, tag_name: tag, assets, prerelease: false, draft: false };
  const verify = (changes) =>
    verifyRecord(
      { ...record, receipts },
      { ...release, ...changes },
      { tag, source, id: String(id) },
    );
  verify({});
  verifyRecord(
    { ...record, receipts },
    { ...release, prerelease: true },
    {
      tag,
      source,
      id: String(id),
      track: 'beta',
    },
  );
  assert.throws(() =>
    verifyRecord({ ...record, receipts }, release, {
      tag,
      source,
      id: String(id),
      track: 'beta',
    }),
  );
  for (const change of [
    { id: 2 },
    { prerelease: true },
    { immutable: true },
    { draft: true },
    { assets: [] },
    { tag_name: 'v4.0.0-beta.8' },
  ])
    assert.throws(() => verify(change));
});

for (const scenario of [
  'staged',
  'full',
  'already',
  'halted',
  'draft',
  'newer',
  'newer-beta',
  'direct',
  'open',
  'older-open',
  'mismatch',
  'review',
  'unknown',
  'wrong-rollout',
]) {
  test(`production promotion: ${scenario}`, async (t) => {
    const actions = [];
    const track = scenario.endsWith('open') ? 'beta' : 'production';
    const current = ['already', 'halted'].includes(scenario);
    const beta = {
      name: record.tag.slice(1),
      versionCodes: [
        ['newer-beta', 'older-open'].includes(scenario)
          ? '12835'
          : scenario === 'open'
            ? '12833'
            : '12834',
      ],
      status: 'completed',
      releaseNotes: [{ language: 'en-US', text: 'Update' }],
    };
    const production = {
      name: current ? '4.0.0' : '3.5.7',
      versionCodes: current ? ['12834'] : scenario === 'newer' ? ['12835'] : ['12822'],
      status:
        scenario === 'halted'
          ? 'halted'
          : scenario === 'draft'
            ? 'draft'
            : current
              ? 'inProgress'
              : 'completed',
    };
    t.mock.method(globalThis, 'fetch', async (url, options) => {
      assert.match(
        url,
        /^https:\/\/androidpublisher.googleapis.com\/androidpublisher\/v3\/applications\/atlow\.chemi\.mymada\/edits/,
      );
      const path = new URL(url).pathname;
      if (path.endsWith('/edits')) return Response.json({ id: '9' });
      if (path.endsWith('/tracks'))
        return Response.json({
          tracks: [
            { track: 'beta', releases: scenario === 'direct' ? [] : [beta] },
            { track: 'internal', releases: [{ status: 'completed', versionCodes: ['12838'] }] },
            { track: 'production', releases: [production] },
          ],
        });
      if (path.endsWith('/bundles'))
        return Response.json({
          bundles: [
            { versionCode: 12834, sha256: scenario === 'mismatch' ? 'other' : record.sha256 },
          ],
        });
      if (path.endsWith('/apks'))
        return Response.json({ apks: scenario === 'newer' ? [{ versionCode: 12835 }] : [] });
      if (options.method === 'DELETE') {
        actions.push('delete');
        return new Response(null, { status: 204 });
      }
      if (path.endsWith(`/tracks/${track}`)) {
        actions.push(track);
        assert.equal(options.method, 'PUT');
        const target = JSON.parse(options.body);
        assert.deepEqual(target.releases, [
          {
            name: track === 'beta' ? '4.0.0-beta.9' : '4.0.0',
            versionCodes: ['12834'],
            releaseNotes: [
              { language: 'iw-IL', text: 'חדש' },
              { language: 'en-US', text: 'Edited' },
            ],
            ...(['full', 'open'].includes(scenario)
              ? { status: 'completed' }
              : { status: 'inProgress', userFraction: 0.1 }),
          },
        ]);
        if (scenario === 'wrong-rollout') target.releases[0].userFraction = 1;
        return Response.json(target);
      }
      if (path.endsWith(':validate')) {
        actions.push('validate');
        return Response.json({ id: '9' });
      }
      if (path.endsWith(':commit')) {
        actions.push('commit');
        assert.equal(new URL(url).search, '?changesInReviewBehavior=ERROR_IF_IN_REVIEW');
        if (scenario === 'unknown') throw new Error('timeout');
        if (scenario === 'review') return new Response('Already in review', { status: 400 });
        return Response.json({ id: '9' });
      }
      assert.fail(`Unexpected request ${path}`);
    });
    const selected = track === 'beta' ? { ...record, tag: `${record.tag}-build.12834` } : record;
    const result = promote(
      'fixture',
      selected,
      scenario === 'full' || track === 'beta' ? 100 : 10,
      {
        track,
        notes: { he: 'חדש', en: 'Edited' },
      },
    );
    const success = ['staged', 'full', 'direct', 'newer-beta', 'open'].includes(scenario);
    if (scenario === 'already') assert.match(await result, /Already submitted/);
    else if (success) assert.match(await result, /Submitted/);
    else await assert.rejects(result, /Inspect|Require|changed|confirm/);
    if (success || ['review', 'unknown'].includes(scenario))
      assert.deepEqual(actions, [track, 'validate', 'commit']);
    else
      assert.deepEqual(
        actions,
        scenario === 'wrong-rollout' ? ['production', 'delete'] : ['delete'],
      );
  });
}
