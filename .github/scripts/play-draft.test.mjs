import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { draftBody, readNotes } from './play-draft.mjs';
import { updateDraft } from './play-prerelease.mjs';

const notes = { he: 'חדש', en: 'Update', prs: [10] };

test('roll up complete notes, preserve editorial changes and validate only the Play sections', () => {
  const first = draftBody(notes, 'abc');
  const full = { he: 'חדש\nעוד', en: 'Update\nMore' };
  const next = { ...notes, full, prs: [10, 11] };
  assert.deepEqual(readNotes(draftBody(next, 'def', first)), full);
  const edited = first.replace('Update', 'My edit').replaceAll('\n', '\r\n');
  const rolled = draftBody(next, 'def', edited);
  assert.deepEqual(readNotes(rolled), { he: notes.he, en: 'My edit' });
  assert.match(rolled, /More\n\n#10, #11\n\nSource: def/);
  assert.equal(draftBody(next, 'def', rolled), rolled);
  assert.throws(() => draftBody(notes, 'abc', 'Free text'), /marker/);
  assert.throws(() => readNotes('Free text'), /headings/);
  assert.throws(() => readNotes(first.replace('חדש', '')), /500/);
  assert.throws(() => readNotes(first.replace('Update', 'a'.repeat(501))), /500/);
  assert.equal(readNotes(first.replace('Update', '😀'.repeat(500))).en, '😀'.repeat(500));
});

test('create and roll a draft in place, leaving published candidates and manual edits intact', async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'play-draft-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const releases = [];
  const sha = (bytes) => createHash('sha256').update(bytes).digest('hex');
  let id = 0;
  const execute = (cmd, sub, path, ...args) => {
    if (cmd === 'git') return assert.equal(sub, 'merge-base');
    assert.equal(sub, 'api');
    if (path.endsWith('?per_page=100')) return JSON.stringify([releases]);
    const current = releases.at(-1);
    if (path === '-X') {
      assert.equal(args[0], 'DELETE');
      assert.ok(current.draft);
      current.assets = current.assets.filter((a) => !args[1].endsWith(`/${a.id}`));
      return '';
    }
    if (args[1] === 'POST') releases.push({ id: ++id, assets: [] });
    const draft = releases.at(-1);
    for (let i = 2; i < args.length; i += 2) {
      const [key, ...value] = args[i + 1].split('=');
      draft[key] = args[i] === '-F' ? JSON.parse(value.join('=')) : value.join('=');
    }
    return JSON.stringify(draft);
  };
  t.mock.method(globalThis, 'fetch', async (url, { body }) => {
    const draft = releases.at(-1);
    assert.ok(draft.draft && draft.prerelease);
    assert.equal(new URL(url).pathname, `/repos/a/b/releases/${draft.id}/assets`);
    draft.assets.push({
      id: ++id,
      name: new URL(url).searchParams.get('name'),
      digest: `sha256:${sha(body)}`,
    });
    return new Response();
  });
  const publish = (n, beta = 12) => {
    const apk = `MyMada-${n}.apk`;
    const digest = sha(apk);
    writeFileSync(join(dir, apk), apk);
    writeFileSync(join(dir, `${apk}.sha256`), `${digest}  ${apk}\n`);
    return updateDraft(
      {
        repo: 'repos/a/b',
        tag: `v4.0.0-beta.${beta}-build.${n}`,
        source: `sha${n}`,
        notes,
        apk,
        digest,
        dir,
      },
      execute,
    );
  };
  const first = await publish(12);
  releases[0].body = first.body.replace('Update', 'Edited');
  const rolled = await publish(13);
  assert.equal(rolled.id, first.id);
  assert.equal(rolled.name, 'MyMada v4.0.0-beta.12');
  assert.equal(rolled.tag_name, 'v4.0.0-beta.12-build.13');
  assert.equal(readNotes(rolled.body).en, 'Edited');
  assert.deepEqual(
    rolled.assets.map((a) => a.name),
    ['MyMada-13.apk', 'MyMada-13.apk.sha256'],
  );
  assert.deepEqual(await publish(13), rolled);
  releases[0].draft = false;
  await assert.rejects(publish(13), /already published/);
  await assert.rejects(publish(14), /already published/);
  assert.notEqual((await publish(14, 13)).id, first.id);
  assert.deepEqual(releases[0], { ...rolled, draft: false });
});
