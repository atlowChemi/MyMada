import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const internal = '<!-- internal-only -->';
const he = '<!-- release notes he -->';
const en = '<!-- release notes en -->';

function note(key, text) {
  const language = key.endsWith('he') ? /[א-ת]/ : /[a-z]/i;
  if (
    !language.test(text) ||
    /<!--|-->|--!>/.test(text) ||
    /^(?:todo|tbd|n\/a|placeholder)\b/i.test(text) ||
    [...text].length > 500
  )
    throw new Error(`Write ${key} in the indicated language on one line, up to 500 characters.`);
  return text;
}

export function releaseNotes(body, { legacyApp } = {}) {
  const lines = body
    .trimEnd()
    .split(/\r?\n/)
    .map((line) => line.trim());
  const markers = lines.filter((line) => /^<!--\s*(internal-only|release notes)\b/i.test(line));
  const headers = lines.filter((line) => /^(?:<!--\s*)?release-notes\s*:/i.test(line));
  if (headers.length === 0) {
    if (markers.length === 1 && markers[0] === internal) return null;
    // Already-merged PRs used unscoped notes. Their audience comes from the Git path filter.
    if (legacyApp && markers.length === 2 && markers.includes(he) && markers.includes(en))
      return {
        [legacyApp]: {
          he: note('he', lines[lines.indexOf(he) + 1] ?? ''),
          en: note('en', lines[lines.indexOf(en) + 1] ?? ''),
        },
      };
  }

  const start = lines.indexOf('release-notes:');
  if (
    markers.length ||
    headers.length !== 1 ||
    lines[start - 1] !== '<!--' ||
    lines.at(-1) !== '-->'
  )
    throw new Error(
      `Use ${internal} alone or end the description with one release-notes footer. See AGENTS.md.`,
    );
  const notes = {};
  for (const line of lines.slice(start + 1, -1)) {
    const match = /^(mymada|admin)-(he|en):\s*(.*)$/.exec(line);
    if (!match)
      throw new Error('Expected mymada-he, mymada-en, admin-he or admin-en in the footer.');
    const [, app, lang, text] = match;
    const pair = (notes[app] ??= {});
    if (pair[lang]) throw new Error(`Duplicate ${app}-${lang} release note.`);
    pair[lang] = note(`${app}-${lang}`, text);
  }
  if (!Object.keys(notes).length || Object.values(notes).some(({ he, en }) => !he || !en))
    throw new Error('Provide both Hebrew and English for each app in the release-notes footer.');
  return notes;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const notes = releaseNotes(readFileSync(0, 'utf8'));
    console.log(notes ? 'Hebrew and English release notes present.' : 'Internal change.');
  } catch (error) {
    console.error(`::error::${error.message}`);
    process.exitCode = 1;
  }
}
