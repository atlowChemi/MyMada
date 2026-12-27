import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { releaseNotes } from './release-notes.mjs';

const internal = '<!-- internal-only -->';
const he = '<!-- release notes he -->\nתיקנו את החיפוש.';
const en = '<!-- release notes en -->\nFixed search.';

const footer = (lines) => `<!--\nrelease-notes:\n${lines}\n-->`;
const admin = 'admin-he: חיפוש\nadmin-en: Search';

test('legacy notes are accepted only when reading merged history for the selected app', () => {
  const body = `Refs #16\n${en}\n\n${he}\n\nTests passed`.replaceAll('\n', '\r\n');
  assert.throws(() => releaseNotes(body));
  assert.deepEqual(releaseNotes(body, { legacyApp: 'admin' }), {
    admin: {
      he: 'תיקנו את החיפוש.',
      en: 'Fixed search.',
    },
  });
  assert.equal(releaseNotes(`Refs #16\n\n${internal}`), null);
});

test('hidden footer accepts complete pairs for either or both apps', () => {
  const body = `Summary\n\n${footer(`${admin}\nmymada-en: Fixed: search\nmymada-he: תיקון`)}\n`;
  assert.deepEqual(releaseNotes(body.replaceAll('\n', '\r\n')), {
    admin: { he: 'חיפוש', en: 'Search' },
    mymada: { he: 'תיקון', en: 'Fixed: search' },
  });
  assert.deepEqual(releaseNotes(footer(admin)), { admin: { he: 'חיפוש', en: 'Search' } });
});

test('rejects missing, contradictory, duplicate and unfinished notes', () => {
  for (const body of [
    '',
    footer(''),
    footer('admin-he: חיפוש'),
    footer(`${admin}\nmymada-en: Search`),
    footer(`${admin}\nadmin-he: שינוי`),
    footer(`${admin}\nother-he: שינוי`),
    footer(`${admin} -->`),
    footer(`${admin}${'x'.repeat(500)}`),
    footer(admin.replace('Search', 'חיפוש')),
    footer(admin.replace('Search', 'TBD')),
    `${footer(admin)}\nMore prose`,
    `${footer(admin)}\n${footer(admin)}`,
    `<!-- release-notes:\n${admin}\n-->\n${footer(admin)}`,
    `${internal}\n${footer(admin)}`,
    `${en}\n${he}\n${footer(admin)}`,
    readFileSync(new URL('../pull_request_template.md', import.meta.url), 'utf8'),
    he,
    en,
    `${internal}\n${internal}`,
    `${internal}\n${he}\n${en}`,
    `${en}\n${he}\n${en}`,
    `${he}\n<!-- release notes en -->\n\nTests passed`,
    `${he}\n<!-- release notes en -->\n<!-- add text -->`,
    `${he}\n${en.replace('Fixed search.', 'TBD')}`,
    `${he}\n${en.replace('Fixed search.', 'א')}`,
    `${en}\n${he.replace('תיקנו את החיפוש.', 'English only')}`,
    `${he}\n${en}${'x'.repeat(500)}`,
  ]) {
    assert.throws(() => releaseNotes(body));
    assert.throws(() => releaseNotes(body, { legacyApp: 'mymada' }));
  }
});
