import { readFileSync, appendFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { execFileSync } from 'node:child_process';
import { request as playRequest, admin, myMada } from './play-preflight.mjs';

export function validateBuild(operation, code, name) {
  if (!['build-beta', 'publish-beta', 'validate-admin', 'publish-admin'].includes(operation))
    throw new Error('Unknown protected build operation');
  return validateVersion(operation, code, name);
}

function validateVersion(operation, code, name) {
  if (!/^[1-9]\d*$/.test(code) || Number(code) > 2100000000)
    throw new Error('Invalid version code');
  if (operation.endsWith('-admin')) {
    if (!/^\d+\.\d+(\.\d+)?$/.test(name)) throw new Error('Expected Admin version such as 2.0');
  } else if (!/^\d+\.\d+\.\d+-beta\.\d+$/.test(name))
    throw new Error('Expected version name such as 4.0.0-beta.5');
  // Play track labels can change on promotion; the signed versionName cannot.
  return name.split('-')[0];
}

export async function release(
  token,
  operation,
  code,
  name,
  bundlePath,
  {
    symbolsPath,
    notes = '',
    hebrewNotes = '',
    uploadCrashlytics,
    record = () => {},
    confirmed = [],
  } = {},
) {
  if (!['validate-beta', 'publish-beta', 'validate-admin', 'publish-admin'].includes(operation))
    throw new Error('Unknown Play release operation');
  const versionName = validateVersion(operation, code, name);
  if (!token) throw new Error('PLAY_ACCESS_TOKEN is required');
  const isAdmin = operation.endsWith('-admin');
  const packageName = isAdmin ? admin : myMada;
  const track = isAdmin ? 'internal' : 'beta';
  const request = playRequest.bind(null, packageName);
  const symbols = readFileSync(symbolsPath);
  if (!symbols.length) throw new Error('Empty native symbols');
  if (operation === 'publish-beta' && typeof uploadCrashlytics !== 'function')
    throw new Error('Missing Crashlytics uploader');
  const bundle = readFileSync(bundlePath);
  if (!bundle.length) throw new Error('Empty bundle');
  const sha256 = createHash('sha256').update(bundle).digest('hex');
  const version = { versionCode: code, versionName, releaseName: name };
  const receipt = (stage) => record({ stage, packageName, ...version, sha256 });
  const edit = await request(token, '', 'POST', {});
  if (!/^\d+$/.test(edit.id)) throw new Error('Play returned an invalid edit ID');
  let committed = false;
  let committing = false;
  let failure;
  try {
    const { tracks = [] } = await request(token, `/${edit.id}/tracks`);
    const { bundles = [] } = await request(token, `/${edit.id}/bundles`);
    const { apks = [] } = await request(token, `/${edit.id}/apks`);
    const highest = Math.max(
      0,
      ...bundles.map((b) => Number(b.versionCode)),
      ...apks.map((a) => Number(a.versionCode)),
      ...tracks.flatMap((t) =>
        (t.releases ?? []).flatMap((r) => (r.versionCodes ?? []).map(Number)),
      ),
    );
    const target = tracks.find((t) => t.track === track);
    if (!target || (target.releases ?? []).some((r) => r.status !== 'completed'))
      throw new Error(
        `Expected existing ${track} track with no pending/staged release; inspect Play first`,
      );
    if (!isAdmin && tracks.some((t) => t.releases?.some((r) => r.status === 'draft')))
      throw new Error('Resolve existing Play drafts before publishing');
    if (!Number.isFinite(highest)) throw new Error('Invalid Play inventory; inspect Play first');
    if (Number(code) <= highest) {
      if (
        operation === 'publish-beta' &&
        bundles.some((b) => String(b.versionCode) === code && b.sha256?.toLowerCase() === sha256) &&
        target.releases?.some((r) => r.versionCodes?.includes(code))
      ) {
        receipt('already-on-beta');
        return { operation, track, ...version, sha256, reviewSubmission: 'already-on-beta' };
      }
      throw new Error(`Version code must exceed Play inventory maximum ${highest}`);
    }
    if (confirmed.some((r) => r.stage === 'play-committed' && r.sha256 === sha256))
      throw new Error('Previous commit missing from inventory; inspect Play before proceeding');
    const upload = async (path, body) => {
      const response = await fetch(
        `https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/${packageName}/edits/${edit.id}/${path}?uploadType=media`,
        {
          method: 'POST',
          headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/octet-stream' },
          body,
          signal: AbortSignal.timeout(300_000),
        },
      );
      if (!response.ok)
        throw new Error(`Play ${path} upload: ${response.status} ${await response.text()}`);
      return response.json();
    };
    const uploaded = await upload('bundles', bundle);
    if (String(uploaded.versionCode) !== code || uploaded.sha256?.toLowerCase() !== sha256)
      throw new Error('Uploaded bundle version/digest does not match the signed candidate');
    receipt('play-bundle');
    const metadata = await upload(`apks/${code}/deobfuscationFiles/nativeCode`, symbols);
    if (metadata.deobfuscationFile?.symbolType !== 'nativeCode')
      throw new Error('Native symbols not confirmed');
    receipt('play-native');
    await request(token, `/${edit.id}/tracks/${track}`, 'PUT', {
      track,
      releases: [
        {
          name,
          versionCodes: [code],
          status: 'completed',
          inAppUpdatePriority: 2,
          releaseNotes: [
            { language: 'iw-IL', text: (isAdmin ? notes : hebrewNotes).trim() },
            { language: 'en-US', text: isAdmin ? '' : notes.trim() },
          ].filter(({ text }) => text),
        },
      ],
    });
    await request(token, `/${edit.id}:validate`, 'POST', {});
    receipt('play-validated');
    if (operation.startsWith('publish-')) {
      if (!isAdmin) {
        for (const stage of ['crashlytics-native', 'crashlytics-mapping']) {
          if (confirmed.some((r) => r.sha256 === sha256 && r.stage === stage)) continue;
          await uploadCrashlytics(stage);
          receipt(stage);
        }
      }
      // Submit automatically, but never cancel an existing review.
      // Commit is never retried: a lost response requires inspecting Play before another attempt.
      receipt('commit-requested');
      committing = true;
      await request(
        token,
        `/${edit.id}:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW`,
        'POST',
        {},
      );
      committed = true;
      receipt('play-committed');
    }
    return {
      operation,
      track,
      ...version,
      sha256,
      committed,
      packageName,
      nativeSymbols: 'uploaded',
      reviewSubmission: committed ? 'submitted-automatically' : 'not-committed',
    };
  } catch (error) {
    if (committing && !committed)
      throw new Error(`Inspect Play before retrying commit: ${error.message}`, { cause: error });
    failure = error;
    throw error;
  } finally {
    if (!committing) {
      try {
        await request(token, `/${edit.id}`, 'DELETE');
      } catch (cleanupError) {
        if (failure)
          throw new AggregateError(
            [failure, cleanupError],
            'Play release and edit cleanup both failed; inspect Play before retrying',
          );
        throw cleanupError;
      }
    }
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const beta = process.env.RELEASE_OPERATION === 'publish-beta';
    const file = `${process.env.RUNNER_TEMP}/beta-receipts.jsonl`;
    const confirmed = beta
      ? readFileSync(file, 'utf8')
          .trim()
          .split('\n')
          .filter(Boolean)
          .map((line) => JSON.parse(line))
      : [];
    if (confirmed.some((r) => r.stage === 'commit-requested'))
      console.log('Checking Play inventory before retrying a previous commit attempt');
    const report = JSON.stringify(
      await release(
        process.env.PLAY_ACCESS_TOKEN,
        process.env.RELEASE_OPERATION,
        process.env.RELEASE_VERSION_CODE,
        process.env.PLAY_RELEASE_NAME,
        process.env.RELEASE_BUNDLE,
        {
          symbolsPath: process.env.PLAY_SYMBOLS,
          notes: beta ? process.env.RELEASE_NOTES : process.env.ADMIN_NOTES,
          hebrewNotes: process.env.BETA_NOTES_HE,
          confirmed,
          record(entry) {
            console.log(JSON.stringify(entry));
            if (beta) appendFileSync(file, `${JSON.stringify(entry)}\n`);
          },
          uploadCrashlytics(stage) {
            execFileSync('bash', ['.github/scripts/play-crashlytics.sh', stage], {
              stdio: 'inherit',
              env: {
                PATH: process.env.PATH,
                HOME: process.env.HOME,
                RUNNER_TEMP: process.env.RUNNER_TEMP,
              },
            });
          },
        },
      ),
      null,
      2,
    );
    console.log(report);
    if (process.env.GITHUB_STEP_SUMMARY)
      appendFileSync(
        process.env.GITHUB_STEP_SUMMARY,
        `## Play release\n\n\`\`\`json\n${report}\n\`\`\`\n`,
      );
  } catch (error) {
    console.error(error.message);
    if (error instanceof AggregateError) error.errors.forEach((e) => console.error(e.message));
    process.exitCode = 1;
  }
}
