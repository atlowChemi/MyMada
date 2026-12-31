import { createHash } from 'node:crypto';

const hash = (value) => createHash('sha256').update(value).digest('hex');
const sections = /^## עברית\n([\s\S]*?)\n## English\n([\s\S]*?)\n## Changes\n([\s\S]*)$/;

export function readNotes(body) {
  const match = sections.exec(body.replaceAll('\r\n', '\n'));
  if (!match) throw new Error('Keep the Hebrew, English and Changes headings in the release');
  const [, hebrew, english] = match;
  const he = hebrew.trim();
  const en = english.trim();
  if (!he || !en || [...he].length > 500 || [...en].length > 500)
    throw new Error('Provide both Play languages, each 1–500 characters, then retry');
  return { he, en };
}

export function draftBody(notes, source, previous = '') {
  const { he = '', en = '' } = notes.full ?? notes;
  const generated = `## עברית\n${he}\n\n## English\n${en}\n\n`;
  let summary = generated;
  if (previous) {
    const body = previous.replaceAll('\r\n', '\n');
    const marker = /<!-- mymada:([a-f0-9]{64}) -->/.exec(body);
    if (!marker || !sections.test(body))
      throw new Error('Inspect edited MyMada draft headings and marker');
    const edited = body.slice(0, body.indexOf('\n## Changes\n') + 1);
    if (hash(edited) !== marker[1]) summary = edited;
  }
  const prs = (notes.prs ?? []).map((n) => `#${n}`).join(', ');
  const changes = summary === generated ? [] : [he, en];
  changes.push(prs, `Source: ${source}`);
  return `${summary}## Changes\n${changes.filter(Boolean).join('\n\n')}\n\n<!-- mymada:${hash(generated)} -->`;
}
