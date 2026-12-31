import { appendFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

export const myMada = 'atlow.chemi.mymada';
export const admin = 'atlow.mymadaadmin';

export function highestCode({ tracks, bundleVersionCodes, apkVersionCodes }) {
  const codes = [
    ...bundleVersionCodes,
    ...apkVersionCodes,
    ...tracks.flatMap((t) => (t.releases ?? []).flatMap((r) => r.versionCodes ?? [])),
  ].map(Number);
  if (codes.some((code) => !Number.isSafeInteger(code) || code < 1))
    throw new Error('Invalid Play inventory; inspect Play first');
  return Math.max(0, ...codes);
}

export async function request(packageName, token, path, method = 'GET', body) {
  if (![myMada, admin].includes(packageName)) throw new Error('Unknown Play package');
  const base = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${packageName}/edits`;
  const response = await fetch(base + path, {
    method,
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    ...(body === undefined ? {} : { body: JSON.stringify(body) }),
    signal: AbortSignal.timeout(60_000),
  });
  if (!response.ok) {
    const text = await response.text();
    const error = new Error(`Play ${method} ${path}: ${response.status} ${text}`);
    error.status = response.status;
    try {
      error.details = JSON.parse(text)?.error?.details;
    } catch {
      // Preserve the original error for non-JSON responses.
    }
    throw error;
  }
  return response.status === 204 ? undefined : response.json();
}

// Play exposes tracks/bundles through an edit. Never commit this inspection edit.
export async function inspectPlay(token, packageName = myMada) {
  if (!token) throw new Error('PLAY_ACCESS_TOKEN is required');
  const edit = await request(packageName, token, '', 'POST', {});
  if (!/^\d+$/.test(edit.id)) throw new Error('Play returned an invalid edit ID');
  let failure;
  try {
    const tracks = await request(packageName, token, `/${edit.id}/tracks`);
    const bundles = await request(packageName, token, `/${edit.id}/bundles`);
    const apks = await request(packageName, token, `/${edit.id}/apks`);
    return {
      packageName,
      tracks: tracks.tracks ?? [],
      bundleVersionCodes: (bundles.bundles ?? []).map((b) => b.versionCode),
      apkVersionCodes: (apks.apks ?? []).map((a) => a.versionCode),
    };
  } catch (error) {
    failure = error;
    throw error;
  } finally {
    try {
      await request(packageName, token, `/${edit.id}`, 'DELETE');
    } catch (cleanupError) {
      if (failure)
        throw new AggregateError(
          [failure, cleanupError],
          'Play inspection and edit cleanup both failed',
        );
      throw cleanupError;
    }
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const report = JSON.stringify(
      await inspectPlay(
        process.env.PLAY_ACCESS_TOKEN,
        process.argv[2] === 'admin' ? admin : myMada,
      ),
      null,
      2,
    );
    console.log(report);
    if (process.env.GITHUB_STEP_SUMMARY)
      appendFileSync(
        process.env.GITHUB_STEP_SUMMARY,
        `## Play release inventory\n\nTemporary edit deleted without committing.\n\n\`\`\`json\n${report}\n\`\`\`\n`,
      );
  } catch (error) {
    console.error(error.message);
    if (error instanceof AggregateError) error.errors.forEach((e) => console.error(e.message));
    process.exitCode = 1;
  }
}
