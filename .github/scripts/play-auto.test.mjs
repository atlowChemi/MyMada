import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { combineNotes, nextVersion, select } from './play-auto.mjs';
import { admin, myMada } from './play-preflight.mjs';

function inventory() {
  return {
    packageName: myMada,
    bundleVersionCodes: [12833],
    apkVersionCodes: [12822],
    tracks: [
      {
        track: 'beta',
        releases: [{ name: '4.0.0-beta.8', status: 'completed', versionCodes: ['12833'] }],
      },
    ],
  };
}

test('allocate per app above every Play code, retaining the configured stable version', () => {
  const play = inventory();
  assert.deepEqual(nextVersion(play, '4.0.0', 'v4.0.0-beta.8'), {
    code: '12834',
    name: '4.0.0-beta.9',
  });
  assert.throws(() => nextVersion(play, '4.0.0', 'v4.0.0-beta.7'), /reconcile/);
  assert.throws(() => nextVersion(play, '3.9.9'), /older/);
  play.apkVersionCodes.push(12840);
  assert.deepEqual(nextVersion(play, '4.1.0'), { code: '12841', name: '4.1.0-beta.1' });
  play.tracks.push({
    track: 'internal',
    releases: [{ status: 'completed', versionCodes: ['12850'] }],
  });
  assert.equal(nextVersion(play, '4.0.0').code, '12851');
  assert.deepEqual(
    nextVersion(
      {
        packageName: admin,
        bundleVersionCodes: [13],
        apkVersionCodes: [],
        tracks: [{ track: 'internal', releases: [{ status: 'completed', versionCodes: ['13'] }] }],
      },
      '2.0',
    ),
    { code: '14', name: '2.0' },
  );
});

test('stop on ambiguous labels, invalid inventory, exhausted codes and drafts', () => {
  const play = inventory();
  for (const code of ['oops', 2100000000]) {
    assert.throws(() => nextVersion({ ...play, apkVersionCodes: [code] }, '4.0.0'));
  }
  assert.throws(() => nextVersion({ ...play, tracks: [] }, '4.0.0'));
  play.tracks[0].releases[0].name = 'unknown';
  assert.throws(() => nextVersion(play, '4.0.0'), /label/);
  play.tracks.push({ track: 'production', releases: [{ status: 'draft' }] });
  assert.throws(() => nextVersion(play, '4.0.0'), /draft/);
});

test('collect only relevant merged PRs since each app tag across skipped pushes', (t) => {
  const cwd = mkdtempSync(join(tmpdir(), 'play-selection-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  const git = (...args) =>
    execFileSync('git', args, {
      cwd,
      encoding: 'utf8',
      env: { ...process.env, GIT_CONFIG_GLOBAL: '/dev/null' },
    }).trim();
  git('init', '-q');
  git('config', 'user.email', 'test@example.org');
  git('config', 'user.name', 'Fixture');
  const prs = new Map();
  function commit(path, number, body) {
    mkdirSync(join(cwd, dirname(path)), { recursive: true });
    writeFileSync(join(cwd, path), String(number));
    git('add', '.');
    git('commit', '-qm', `Change ${number}`);
    prs.set(git('rev-parse', 'HEAD'), {
      number,
      body,
      merged_at: 'today',
      base: { ref: 'master' },
    });
  }
  function command(cmd, ...args) {
    if (cmd === 'git') return git(...args);
    return JSON.stringify([prs.get(args[1].split('/').at(-2))]);
  }
  commit('apps/admin/src/main/old.kt', 1);
  git('tag', 'admin-v2.0-13');
  git('tag', 'v4.0.0-beta.8');
  commit('apps/mymada/src/androidTest/test.kt', 2);
  commit('services/backend/src/service.ts', 3);
  assert.equal(select('mymada', command), null);
  assert.equal(select('admin', command), null);
  const body = '<!-- release notes he -->\nחיפוש\n<!-- release notes en -->\nSearch';
  commit('apps/mymada/src/main/app.kt', 4, body);
  commit('apps/mymada/src/main/other.kt', 4, body);
  assert.equal(select('admin', command), null);
  commit('packages/common-android/src/main/shared.kt', 5, '<!-- internal-only -->');
  assert.deepEqual(select('mymada', command), {
    he: 'חיפוש',
    en: 'Search',
    prs: [4],
    lastTag: 'v4.0.0-beta.8',
  });
  assert.deepEqual(select('admin', command), { he: '', en: '', prs: [], lastTag: 'admin-v2.0-13' });
  git('tag', 'v4.0.0-beta.9');
  assert.equal(select('mymada', command), null);
  commit('apps/admin/src/main/new.kt', 6, '');
  assert.throws(() => select('admin', command), /exactly once/);
  assert.throws(() => combineNotes([{ he: 'א'.repeat(500) }, { he: 'ב' }]), /500/);
});
