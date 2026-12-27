import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const internal = '<!-- internal-only -->';
const he = '<!-- release notes he -->';
const en = '<!-- release notes en -->';

export function releaseNotes(body) {
  const lines = body.split(/\r?\n/).map((line) => line.trim());
  const markers = lines.filter((line) => /^<!--\s*(internal-only|release notes)\b/i.test(line));
  if (markers.length === 1 && markers[0] === internal) return null;
  if (markers.length !== 2 || !markers.includes(he) || !markers.includes(en))
    throw new Error(`Use ${internal} alone or include both ${he} and ${en} exactly once.`);

  function note(marker, language) {
    const text = lines[lines.indexOf(marker) + 1] ?? '';
    if (
      !language.test(text) ||
      text.includes('<!--') ||
      /^(?:todo|tbd|n\/a|placeholder)\b/i.test(text) ||
      [...text].length > 500
    )
      throw new Error(
        `Write a release note in the indicated language directly below ${marker} (one line, up to 500 characters).`,
      );
    return text;
  }
  return { he: note(he, /[א-ת]/), en: note(en, /[a-z]/i) };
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
