import { execFileSync } from 'node:child_process';
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { candidate, originalSource, verifyAssets } from './play-prerelease.mjs';
import { highestCode, myMada, request } from './play-preflight.mjs';
import { readNotes } from './play-draft.mjs';
import { betaTag } from './play-auto.mjs';

const env = process.env;
const gh = (...args) => execFileSync('gh', args, { encoding: 'utf8' });
const api = (path) => JSON.parse(gh('api', `repos/${env.GITHUB_REPOSITORY}/${path}`));

export function verifyRecord(record, release, { tag, id, source, track = 'production' }) {
  const original = candidate(tag, record.receipts);
  if (
    record.source !== source ||
    record.tag !== tag ||
    record.id !== release.id ||
    String(release.id) !== id ||
    release.tag_name !== tag ||
    release.prerelease !== (track === 'beta') ||
    release.draft ||
    release.immutable ||
    record.versionCode !== original.versionCode ||
    record.versionName !== original.versionName ||
    record.sha256 !== original.sha256 ||
    record.apk !== `MyMada-${original.versionCode}.apk`
  )
    throw new Error('Release does not match the original beta publication');
  verifyAssets(release, record.apk, record.digest);
}

export function verifyProducer(run, record, source, repositoryId, lookup) {
  const path = { workflow_dispatch: 'android-publish', workflow_run: 'android-auto' }[run.event];
  if (
    !path ||
    run.path !== `.github/workflows/${path}.yml` ||
    run.head_branch !== 'master' ||
    run.status !== 'completed'
  )
    throw new Error('Untrusted release record producer');
  if (record.originalRun !== undefined) {
    if (
      run.event !== 'workflow_dispatch' ||
      !/^[1-9]\d*$/.test(record.originalRun) ||
      originalSource(lookup(record.originalRun), repositoryId) !== source
    )
      throw new Error('Recovery does not match the original automatic publisher');
  } else if (run.head_sha !== source) throw new Error('Publisher source mismatch');
}

function verifyGitHub() {
  const { TAG: tag, SOURCE: source, RELEASE_ID: id } = env;
  const { artifacts } = api(`actions/artifacts?name=mymada-release-${tag}`);
  const matches = artifacts.filter(
    (a) =>
      !a.expired &&
      a.workflow_run?.head_branch === 'master' &&
      a.workflow_run.head_repository_id === Number(env.GITHUB_REPOSITORY_ID),
  );
  if (matches.length !== 1) throw new Error('Expected one unexpired master release record');
  const run = api(`actions/runs/${matches[0].workflow_run.id}`);
  if (run.head_sha !== matches[0].workflow_run.head_sha)
    throw new Error('Release artifact source mismatch');
  gh(
    'run',
    'download',
    String(run.id),
    '-n',
    `mymada-release-${tag}`,
    '-D',
    `${env.RUNNER_TEMP}/verified`,
  );
  const record = readRecord();
  verifyProducer(run, record, source, env.GITHUB_REPOSITORY_ID, (id) => api(`actions/runs/${id}`));
  const release = api(`releases/${id}`);
  const track = env.PROMOTION_TRACK;
  verifyRecord(record, release, { tag, id, source, track });
  const notes = readNotes(release.body ?? '');
  writeFileSync(`${env.RUNNER_TEMP}/verified/notes.json`, JSON.stringify(notes));
  if (api(`git/ref/tags/${tag}`).object.sha !== source) throw new Error('Beta tag moved');
  if (track === 'beta') return;
  const stable = `refs/tags/v${record.versionName}`;
  if (
    api(`git/matching-refs/tags/v${record.versionName}`).some(
      (r) => r.ref === stable && r.object.sha !== source,
    )
  )
    throw new Error('Stable tag already points to another commit');
}

function readRecord() {
  return JSON.parse(readFileSync(`${env.RUNNER_TEMP}/verified/release.json`, 'utf8'));
}

export async function promote(token, record, percent, { track, notes }) {
  if (!['beta', 'production'].includes(track) || (track === 'beta' && percent !== 100))
    throw new Error('Invalid promotion target');
  if (!token || !Number.isInteger(percent) || percent < 1 || percent > 100)
    throw new Error('Expected production credentials and a rollout percentage from 1 to 100');
  const { versionCode: code, versionName, sha256, tag } = record;
  const play = request.bind(null, myMada, token);
  const edit = await play('', 'POST', {});
  if (!/^\d+$/.test(edit.id)) throw new Error('Invalid Play edit');
  const base = `/${edit.id}`;
  let committing = false;
  try {
    const { tracks } = await play(`${base}/tracks`);
    const { bundles } = await play(`${base}/bundles`);
    const production = tracks.find((t) => t.track === 'production')?.releases ?? [];
    const target = tracks.find((t) => t.track === track);
    if (!bundles.some((b) => String(b.versionCode) === code && b.sha256?.toLowerCase() === sha256))
      throw new Error('Original signed AAB missing or changed');
    const existing = target?.releases?.find((r) => r.versionCodes?.includes(code));
    const name = track === 'beta' ? betaTag(tag).slice(1) : versionName;
    // A newer internal build or open beta must not invalidate a production candidate.
    const highest = highestCode({
      tracks: tracks.filter((t) => t.track === 'production' || t.track === track),
      bundleVersionCodes: [],
      apkVersionCodes: [],
    });
    if (
      !target ||
      highest > Number(code) ||
      (highest === Number(code) && !existing) ||
      !production.length ||
      tracks.some((t) => t.releases?.some((r) => r !== existing && r.status !== 'completed'))
    )
      throw new Error('Require an upgrade on the selected track and no pending releases');
    if (existing) {
      if (existing.name !== name || !['inProgress', 'completed'].includes(existing.status))
        throw new Error('Inspect the existing rollout');
      return `Already submitted to ${track}; no changes made`;
    }
    const rollout =
      percent === 100
        ? { status: 'completed' }
        : { status: 'inProgress', userFraction: percent / 100 };
    const updated = await play(`${base}/tracks/${track}`, 'PUT', {
      track,
      releases: [
        {
          name,
          versionCodes: [code],
          releaseNotes: [
            { language: 'iw-IL', text: notes.he },
            { language: 'en-US', text: notes.en },
          ],
          ...rollout,
        },
      ],
    });
    const applied = updated.releases?.find((r) => r.versionCodes?.includes(code));
    if (
      updated.track !== track ||
      applied?.status !== rollout.status ||
      applied.versionCodes.length !== 1 ||
      applied.name !== name ||
      applied.userFraction !== rollout.userFraction
    )
      throw new Error('Play did not confirm the requested rollout');
    await play(`${base}:validate`, 'POST', {});
    committing = true;
    await play(`${base}:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW`, 'POST', {});
    return `Submitted ${name} (${code}) for ${percent}% ${track} rollout; verify approval in Play`;
  } catch (error) {
    if (committing)
      throw new Error(`Inspect Play before retrying: ${error.message}`, { cause: error });
    throw error;
  } finally {
    if (!committing) await play(base, 'DELETE');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  if (process.argv[2] === 'verify') verifyGitHub();
  else if (process.argv[2] === 'promote') {
    const status = await promote(env.PLAY_ACCESS_TOKEN, readRecord(), Number(env.ROLLOUT_PERCENT), {
      track: env.PROMOTION_TRACK,
      notes: JSON.parse(readFileSync(`${env.RUNNER_TEMP}/verified/notes.json`)),
    });
    console.log(status);
    appendFileSync(env.GITHUB_STEP_SUMMARY, `${status}\n`);
  } else throw new Error('Unknown operation');
}
