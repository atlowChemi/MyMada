import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { myMada } from './play-preflight.mjs';
import { validateBuild } from './play-beta.mjs';
import { betaTag, productionChanges, select } from './play-auto.mjs';
import { draftBody } from './play-draft.mjs';

const signer = '5941a1b4666c2e9483b22e16e7253a56aa61550ee8dc83bf0c9214de5fa80602';
const env = process.env;
const run = (cmd, ...args) => execFileSync(cmd, args, { encoding: 'utf8' }).trim();

export function candidate(tag, receipts) {
  const { versionCode, versionName, releaseName, sha256, stage } = receipts.at(-1);
  if (
    tag !== (receipts.at(-1).tag ?? `v${releaseName}`) ||
    (tag !== `v${releaseName}` && tag !== `v${releaseName}-build.${versionCode}`) ||
    validateBuild('publish-beta', versionCode, releaseName) !== versionName ||
    !/^[a-f0-9]{64}$/.test(sha256) ||
    !['play-committed', 'already-on-beta'].includes(stage)
  )
    throw new Error('Missing or inconsistent MyMada beta submission');
  for (const step of [
    'play-bundle',
    'play-native',
    'play-validated',
    'crashlytics-native',
    'crashlytics-mapping',
  ]) {
    if (
      !receipts.some(
        (r) =>
          r.packageName === myMada &&
          r.stage === step &&
          r.versionCode === versionCode &&
          r.sha256 === sha256,
      )
    )
      throw new Error(`Missing ${step} receipt for this bundle`);
  }
  return { tag, versionName, versionCode, sha256 };
}

export async function universalApk(token, code) {
  const base = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${myMada}/generatedApks/${code}`;
  const options = { headers: { Authorization: `Bearer ${token}` } };
  // Play may still be generating APKs after accepting the edit. Retry reads only.
  for (let attempt = 0; attempt < 10; attempt++) {
    if (attempt) await delay(15_000);
    const list = await fetch(base, { ...options, signal: AbortSignal.timeout(30_000) });
    if (list.status === 404) continue;
    if (!list.ok) throw new Error(`List Play APKs: ${list.status}`);
    const { generatedApks = [] } = await list.json();
    const ids = generatedApks.map((key) => key.generatedUniversalApk?.downloadId).filter(Boolean);
    if (!ids.length) continue;
    if (ids.length !== 1) throw new Error('Ambiguous Play universal APK signing keys');
    const response = await fetch(
      `${base}/downloads/${encodeURIComponent(ids[0])}:download?alt=media`,
      {
        ...options,
        signal: AbortSignal.timeout(120_000),
      },
    );
    if (!response.ok) throw new Error(`Download Play APK: ${response.status}`);
    return Buffer.from(await response.arrayBuffer());
  }
  throw new Error('Play universal APK not ready; retry the prerelease job only');
}

export function verifyApk(path, { versionCode, versionName }, execute = run) {
  const tools = `${env.ANDROID_HOME}/build-tools/37.0.0`;
  const certs = execute(`${tools}/apksigner`, 'verify', '--print-certs', path);
  // Play prints its distribution stamp alongside the APK signing certificates.
  const digests = certs
    .split(/\r?\n/)
    .filter(
      (line) =>
        !line.startsWith('Source Stamp Signer: ') && line.includes('certificate SHA-256 digest:'),
    )
    .map((line) => line.match(/certificate SHA-256 digest: ([a-f0-9]{64})$/i)?.[1].toLowerCase());
  if (!digests.length || digests.some((digest) => digest !== signer))
    throw new Error('Unexpected APK signing certificate');
  const manifest = execute(`${tools}/aapt`, 'dump', 'badging', path);
  if (
    !manifest.startsWith(
      `package: name='${myMada}' versionCode='${versionCode}' versionName='${versionName}'`,
    )
  )
    throw new Error('Unexpected APK package or version');
}

export function changelog({ he, en, full, prs = [] }, sha) {
  if (full) ({ he, en } = full);
  return [he, en, prs.map((n) => `#${n}`).join(', '), `Source: ${sha}`]
    .filter(Boolean)
    .join('\n\n');
}

export function verifyAssets(published, apk, digest) {
  const checksum = createHash('sha256').update(`${digest}  ${apk}\n`).digest('hex');
  if (
    published.assets.length !== 2 ||
    !published.assets.some((a) => a.name === apk && a.digest === `sha256:${digest}`) ||
    !published.assets.some((a) => a.name === `${apk}.sha256` && a.digest === `sha256:${checksum}`)
  )
    throw new Error('GitHub release assets differ from the verified Play download');
}

export function originalSource(producer, repositoryId) {
  if (
    producer.event !== 'workflow_run' ||
    producer.path !== '.github/workflows/android-auto.yml' ||
    producer.head_repository?.id !== Number(repositoryId) ||
    producer.head_branch !== 'master' ||
    producer.status !== 'completed' ||
    !/^[0-9a-f]{40}$/.test(producer.head_sha)
  )
    throw new Error('Expected a completed automatic release from this repository on master');
  return producer.head_sha;
}

export async function updateDraft({ repo, tag, source, notes, apk, digest, dir }, execute = run) {
  const api = (...args) => JSON.parse(execute('gh', 'api', ...args));
  const releases = api(`${repo}/releases?per_page=100`, '--paginate', '--slurp')
    .flat()
    .filter((r) => /^v\d+\.\d+\.\d+-beta\.\d+$/.test(betaTag(r.tag_name)));
  if (releases.some((r) => !r.draft && betaTag(r.tag_name) === betaTag(tag)))
    throw new Error('Candidate already published; inspect before retrying');
  const drafts = releases.filter((r) => r.draft);
  if (drafts.length > 1) throw new Error('Resolve multiple MyMada drafts first');
  const old = drafts[0];
  if (old) {
    if (!old.prerelease || !old.body?.includes('<!-- mymada:'))
      throw new Error('Refusing to replace an unmanaged draft');
    execute('git', 'merge-base', '--is-ancestor', `refs/tags/${old.tag_name}`, source);
  }
  const fields = [
    '-f',
    `tag_name=${tag}`,
    '-f',
    `target_commitish=${source}`,
    '-f',
    `name=${old && old.name !== `MyMada ${betaTag(old.tag_name)}` ? old.name : `MyMada ${betaTag(tag)}`}`,
    '-f',
    `body=${draftBody(notes, source, old?.body)}`,
  ];
  const draft =
    old ??
    api(`${repo}/releases`, '-X', 'POST', '-F', 'draft=true', '-F', 'prerelease=true', ...fields);
  const path = `${repo}/releases/${draft.id}`;
  const expected = [apk, `${apk}.sha256`];
  const stale = draft.assets.filter((a) => !expected.includes(a.name));
  if (stale.some((a) => !/^MyMada-\d+\.apk(?:\.sha256)?$/.test(a.name)))
    throw new Error('Unexpected draft assets; inspect before retrying');
  for (const name of expected) {
    if (draft.assets.some((a) => a.name === name)) continue;
    const response = await fetch(`https://uploads.github.com/${path}/assets?name=${name}`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${env.GITHUB_TOKEN}`,
        'Content-Type': 'application/octet-stream',
      },
      body: readFileSync(`${dir}/${name}`),
      signal: AbortSignal.timeout(120_000),
    });
    if (!response.ok) throw new Error(`Draft asset upload failed: ${response.status}`);
  }
  const current = api(path);
  if (
    !current.draft ||
    !current.prerelease ||
    current.tag_name !== draft.tag_name ||
    current.body !== draft.body ||
    current.name !== draft.name
  )
    throw new Error('Draft changed during upload; inspect before retrying');
  verifyAssets({ assets: current.assets.filter((a) => expected.includes(a.name)) }, apk, digest);
  if (old) api(path, '-X', 'PATCH', ...fields);
  for (const asset of stale) {
    if (!api(path).draft) throw new Error('Draft published during update; inspect assets');
    execute('gh', 'api', '-X', 'DELETE', `${repo}/releases/assets/${asset.id}`);
  }
  const result = api(path);
  if (!result.draft || !result.prerelease || result.tag_name !== tag)
    throw new Error('Unexpected GitHub draft state');
  verifyAssets(result, apk, digest);
  return result;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const dir = env.RUNNER_TEMP;
  const repo = `repos/${env.GITHUB_REPOSITORY}`;
  let source = env.GITHUB_SHA;
  let originalRun;
  if (env.RECOVER === 'true') {
    if (!/^[1-9]\d*$/.test(env.ORIGINAL_RUN))
      throw new Error('Expected an automatic release run ID');
    originalRun = env.ORIGINAL_RUN;
    const producer = JSON.parse(run('gh', 'api', `${repo}/actions/runs/${originalRun}`));
    source = originalSource(producer, env.GITHUB_REPOSITORY_ID);
    run('git', 'merge-base', '--is-ancestor', source, env.GITHUB_SHA);
    run(
      'gh',
      'run',
      'download',
      originalRun,
      '-n',
      `beta-receipts-${producer.run_attempt}`,
      '-D',
      dir,
    );
  }
  const receipts = readFileSync(`${dir}/beta-receipts.jsonl`, 'utf8')
    .trim()
    .split('\n')
    .map((line) => JSON.parse(line));
  const last = receipts.at(-1);
  const release = candidate(originalRun ? (last.tag ?? `v${last.releaseName}`) : env.TAG, receipts);
  const ref = JSON.parse(run('gh', 'api', `${repo}/git/ref/tags/${release.tag}`));
  if (ref.object.sha !== source) throw new Error('Testing tag moved');
  if (originalRun) {
    const existing = JSON.parse(
      run('gh', 'api', `${repo}/actions/artifacts?name=mymada-release-${release.tag}`),
    );
    if (existing.artifacts.some((a) => !a.expired && a.workflow_run?.head_branch === 'master'))
      throw new Error('A release record already exists; inspect before recovering');
  }
  const apk = `MyMada-${release.versionCode}.apk`;
  const bytes = await universalApk(env.PLAY_ACCESS_TOKEN, release.versionCode);
  writeFileSync(`${dir}/${apk}`, bytes);
  verifyApk(`${dir}/${apk}`, release);
  const digest = createHash('sha256').update(bytes).digest('hex');
  writeFileSync(`${dir}/${apk}.sha256`, `${digest}  ${apk}\n`);
  const internal = receipts.at(-1).track === 'internal';
  const notes = internal
    ? productionChanges(source)
    : originalRun
      ? select('mymada', run, source)
      : env.NOTES
        ? JSON.parse(env.NOTES)
        : { he: env.BETA_HE, en: env.BETA_EN };
  if (!notes) throw new Error('Cannot recover the original MyMada changes');
  let published;
  if (internal) {
    const latest = run(
      'git',
      'describe',
      '--first-parent',
      '--tags',
      '--match',
      'v*-beta.*',
      '--abbrev=0',
      env.GITHUB_SHA,
    );
    if (latest !== release.tag) throw new Error('Cannot roll the draft back to an older candidate');
    published = await updateDraft({ repo, tag: release.tag, source, notes, apk, digest, dir });
  } else {
    const body = changelog(notes, source);
    writeFileSync(`${dir}/notes.md`, body);
    const tags = run(
      'gh',
      'api',
      `${repo}/releases?per_page=100`,
      '--paginate',
      '--jq',
      '.[].tag_name',
    );
    if (!tags.split('\n').includes(release.tag)) {
      run(
        'gh',
        'release',
        'create',
        release.tag,
        '--verify-tag',
        '--prerelease',
        '--latest=false',
        '--title',
        `MyMada ${release.tag}`,
        '--notes-file',
        `${dir}/notes.md`,
        `${dir}/${apk}`,
        `${dir}/${apk}.sha256`,
      );
    }
    published = JSON.parse(run('gh', 'api', `${repo}/releases/tags/${release.tag}`));
    if (!published.prerelease || published.draft || published.body.trim() !== body.trim())
      throw new Error('Inspect existing GitHub release and assets before retrying');
    verifyAssets(published, apk, digest);
  }
  writeFileSync(
    `${dir}/release.json`,
    JSON.stringify({
      ...release,
      source,
      originalRun,
      id: published.id,
      apk,
      digest,
      notes,
      receipts,
    }),
  );
  appendFileSync(env.GITHUB_OUTPUT, `tag=${release.tag}\n`);
}
