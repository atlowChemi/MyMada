import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { releaseNotes } from './release-notes.mjs';

const internal = '<!-- internal-only -->';
const he = '<!-- release notes he -->\nתיקנו את החיפוש.';
const en = '<!-- release notes en -->\nFixed search.';

test('extracts both notes independently of order, surrounding prose and CRLF', () => {
  assert.deepEqual(
    releaseNotes(`Refs #16\n${en}\n\n${he}\n\nTests passed`.replaceAll('\n', '\r\n')),
    {
      he: 'תיקנו את החיפוש.',
      en: 'Fixed search.',
    },
  );
  assert.equal(releaseNotes(`Refs #16\n\n${internal}`), null);
});

test('rejects missing, contradictory, duplicate and unfinished notes', () => {
  for (const body of [
    '',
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
  ])
    assert.throws(() => releaseNotes(body));
});
