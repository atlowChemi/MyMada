import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { combineNotes, nextVersion, productionChanges, select } from './play-auto.mjs';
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
    releases: [{ name: '4.0.0-beta.10', status: 'completed', versionCodes: ['12850'] }],
  });
  assert.deepEqual(nextVersion(play, '4.0.0', 'v4.0.0-beta.10'), {
    code: '12851',
    name: '4.0.0-beta.9',
  });
  assert.throws(() => nextVersion(play, '4.0.0', 'v4.0.0-beta.8'), /reconcile/);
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

test('internal builds advance only the code until a beta is published', () => {
  const play = inventory();
  play.tracks[0].releases[0].name = '4.0.0-beta.11';
  const internal = { name: '4.0.0-beta.12', status: 'completed', versionCodes: ['12837'] };
  play.tracks.push({ track: 'internal', releases: [internal] });
  assert.deepEqual(nextVersion(play, '4.0.0', 'v4.0.0-beta.12'), {
    code: '12838',
    name: '4.0.0-beta.12',
  });
  const tag = 'v4.0.0-beta.12-build.12838';
  assert.throws(() => nextVersion(play, '4.0.0', tag), /reconcile/);
  internal.versionCodes = ['12838'];
  assert.deepEqual(nextVersion(play, '4.0.0', tag), {
    code: '12839',
    name: '4.0.0-beta.12',
  });
  assert.deepEqual(nextVersion(play, '4.0.0', tag, [tag, 'v4.0.0-beta.11']), {
    code: '12839',
    name: '4.0.0-beta.13',
  });
  assert.equal(nextVersion(play, '4.1.0', tag, [tag]).name, '4.1.0-beta.1');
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

test('identify stacked PRs by exact merge commit and reject ambiguous matches', () => {
  const stacked = {
    number: 558,
    merged_at: 'today',
    merge_commit_sha: 'abc',
    base: { ref: 'redesign/shared-material-theme' },
    body: '<!-- internal-only -->',
  };
  const selectWith = (...prs) =>
    select('mymada', (cmd, op) => {
      if (cmd === 'gh') return JSON.stringify(prs);
      return op === 'describe' ? 'v4.0.0-beta.9' : 'abc';
    });
  assert.deepEqual(selectWith(stacked).prs, []);
  assert.throws(() => selectWith({ ...stacked, merge_commit_sha: 'def' }), /Cannot identify/);
  assert.throws(() => selectWith({ ...stacked, merged_at: null }), /Cannot identify/);
  assert.throws(() => selectWith(stacked, { ...stacked, number: 559 }), /Cannot identify/);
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
  git('tag', 'v3.6.0');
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
  const tagged = git('rev-parse', 'HEAD');
  assert.equal(select('mymada', command), null);
  const shared = 'packages/common-android/src/main/shared.kt';
  commit(shared, 6, '<!--\nrelease-notes:\nadmin-he: ניהול\nadmin-en: Manage\n-->');
  assert.deepEqual(select('mymada', command), {
    he: '',
    en: '',
    prs: [],
    lastTag: 'v4.0.0-beta.9',
  });
  commit(shared, 7, '<!--\nrelease-notes:\nmymada-he: עזרה\nmymada-en: Help\n-->');
  commit(
    shared,
    8,
    '<!--\nrelease-notes:\nmymada-he: בית\nmymada-en: Home\nadmin-he: דוח\nadmin-en: Report\n-->',
  );
  assert.deepEqual(select('admin', command), {
    he: 'ניהול\nדוח',
    en: 'Manage\nReport',
    prs: [6, 8],
    lastTag: 'admin-v2.0-13',
  });
  assert.deepEqual(select('mymada', command), {
    he: 'עזרה\nבית',
    en: 'Help\nHome',
    prs: [7, 8],
    lastTag: 'v4.0.0-beta.9',
  });
  commit('apps/admin/src/main/new.kt', 9, '');
  assert.deepEqual(select('mymada', command, tagged), {
    he: 'חיפוש',
    en: 'Search',
    prs: [4],
    lastTag: 'v4.0.0-beta.8',
  });
  assert.throws(() => select('admin', command), /footer/);
  // Publishing a beta does not reset What's New. A stable promotion does.
  assert.deepEqual(productionChanges('HEAD', command).prs, [4, 7, 8]);
  git('tag', 'v4.0.0', tagged);
  assert.deepEqual(productionChanges('HEAD', command).prs, [7, 8]);
});

test('Play keeps the most recent complete bilingual notes, including newlines at the limit', () => {
  const first = { he: 'ראשון', en: 'First' };
  const second = { he: 'ב', en: 'Second' };
  const last = { he: 'א'.repeat(497) + '🚑', en: 'Last' };
  const expected = { he: `ב\n${last.he}`, en: 'Second\nLast' };
  assert.deepEqual(combineNotes([second, last]), expected);
  assert.deepEqual(combineNotes([first, second, last]), {
    ...expected,
    full: { he: `ראשון\n${expected.he}`, en: `First\n${expected.en}` },
    omitted: 1,
  });
  const long = { he: 'חדש', en: 'A'.repeat(500) };
  assert.deepEqual(combineNotes([first, long]), {
    ...long,
    full: { he: 'ראשון\nחדש', en: `First\n${long.en}` },
    omitted: 1,
  });
});
