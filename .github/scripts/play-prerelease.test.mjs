import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { candidate, changelog, universalApk, verifyApk, verifyAssets } from './play-prerelease.mjs';

test('prerelease requires MyMada receipts for the same signed bundle and stable installed version', () => {
  const tag = 'v4.0.0-beta.9';
  const receipts = [
    'play-bundle',
    'play-native',
    'play-validated',
    'crashlytics-native',
    'crashlytics-mapping',
    'play-committed',
  ].map((stage) => ({
    stage,
    packageName: 'atlow.chemi.mymada',
    versionCode: '12834',
    versionName: '4.0.0',
    releaseName: tag.slice(1),
    sha256: 'a'.repeat(64),
  }));
  assert.equal(candidate(tag, receipts).versionCode, '12834');
  const buildTag = `${tag}-build.12834`;
  const internal = receipts.map((r) => ({ ...r, tag: buildTag }));
  assert.equal(candidate(buildTag, internal).tag, buildTag);
  assert.throws(() => candidate(tag, internal));
  const wrong = `${tag}-build.12835`;
  assert.throws(() =>
    candidate(
      wrong,
      receipts.map((r) => ({ ...r, tag: wrong })),
    ),
  );
  assert.throws(() => candidate(tag, receipts.slice(0, -1)));
  assert.throws(() => candidate('admin-v2.0-14', receipts));
  assert.throws(() =>
    candidate(
      tag,
      receipts.map((r) => ({ ...r, versionName: tag.slice(1) })),
    ),
  );
  receipts[1].sha256 = 'b'.repeat(64);
  assert.throws(() => candidate(tag, receipts), /play-native/);
});

test('download only the generated universal APK for this version', async (t) => {
  const key = { generatedUniversalApk: { downloadId: 'id/1' } };
  const keys = [key];
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer fixture');
    assert.match(url, /applications\/atlow\.chemi\.mymada\/generatedApks\/12834/);
    if (url.endsWith('12834')) return Response.json({ generatedApks: keys });
    assert.ok(url.endsWith('/downloads/id%2F1:download?alt=media'));
    return new Response('apk');
  });
  assert.equal((await universalApk('fixture', '12834')).toString(), 'apk');
  keys.push(key);
  await assert.rejects(universalApk('fixture', '12834'), /Ambiguous/);
});

test('reject wrong signing identity, version, or changed public checksum', () => {
  const version = { versionCode: '12834', versionName: '4.0.0' };
  const cert = '5941a1b4666c2e9483b22e16e7253a56aa61550ee8dc83bf0c9214de5fa80602';
  const run = (tool) =>
    tool.endsWith('apksigner')
      ? `V3.0 Signer: certificate SHA-256 digest: ${cert}`
      : "package: name='atlow.chemi.mymada' versionCode='12834' versionName='4.0.0'";
  verifyApk('fixture', version, run);
  const other = 'd'.repeat(64);
  const stamp = `Source Stamp Signer: certificate SHA-256 digest: ${other}`;
  verifyApk('fixture', version, (tool) =>
    tool.endsWith('apksigner') ? `${run(tool)}\n${stamp}` : run(tool),
  );
  for (const output of [
    stamp.replace(other, cert),
    `${run('apksigner').replace(cert, other)}\n${stamp.replace(other, cert)}`,
    `${run('apksigner')}\nV2 Signer: certificate SHA-256 digest: ${other}\n${stamp}`,
  ])
    assert.throws(() => verifyApk('fixture', version, () => output), /certificate/);
  assert.throws(() => verifyApk('fixture', version, () => 'unsigned'), /certificate/);
  assert.throws(() => verifyApk('fixture', { ...version, versionCode: '14' }, run), /version/);
  const digest = 'c'.repeat(64);
  const checksum = createHash('sha256').update(`${digest}  app.apk\n`).digest('hex');
  const assets = [
    { name: 'app.apk', digest: `sha256:${digest}` },
    { name: 'app.apk.sha256', digest: `sha256:${checksum}` },
  ];
  verifyAssets({ assets }, 'app.apk', digest);
  assets[1].digest = 'changed';
  assert.throws(() => verifyAssets({ assets }, 'app.apk', digest));
  assert.equal(
    changelog({ he: 'בדיקה', en: 'Test', prs: [1, 2] }, 'abc'),
    'בדיקה\n\nTest\n\n#1, #2\n\nSource: abc',
  );
  assert.equal(
    changelog({ he: 'ב', en: 'B', full: { he: 'א\nב', en: 'A\nB' }, prs: [1, 2] }, 'abc'),
    'א\nב\n\nA\nB\n\n#1, #2\n\nSource: abc',
  );
});
