import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';
import { pathToFileURL } from 'node:url';
import { myMada } from './play-preflight.mjs';
import { validateBuild } from './play-beta.mjs';

const signer = '5941a1b4666c2e9483b22e16e7253a56aa61550ee8dc83bf0c9214de5fa80602';
const env = process.env;
const run = (cmd, ...args) => execFileSync(cmd, args, { encoding: 'utf8' }).trim();

export function candidate(tag, receipts) {
  const { versionCode, versionName, releaseName, sha256, stage } = receipts.at(-1);
  if (
    tag !== `v${releaseName}` ||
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
  const digests = [...certs.matchAll(/certificate SHA-256 digest: ([a-f0-9]+)/gi)].map((m) =>
    m[1].toLowerCase(),
  );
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

export function changelog({ he, en, prs = [] }, sha) {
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

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const dir = env.RUNNER_TEMP;
  const receipts = readFileSync(`${dir}/beta-receipts.jsonl`, 'utf8')
    .trim()
    .split('\n')
    .map((line) => JSON.parse(line));
  const release = candidate(env.TAG, receipts);
  const repo = `repos/${env.GITHUB_REPOSITORY}`;
  const ref = JSON.parse(run('gh', 'api', `${repo}/git/ref/tags/${release.tag}`));
  if (ref.object.sha !== env.GITHUB_SHA) throw new Error('Testing tag moved');
  const apk = `MyMada-${release.versionCode}.apk`;
  const bytes = await universalApk(env.PLAY_ACCESS_TOKEN, release.versionCode);
  writeFileSync(`${dir}/${apk}`, bytes);
  verifyApk(`${dir}/${apk}`, release);
  const digest = createHash('sha256').update(bytes).digest('hex');
  writeFileSync(`${dir}/${apk}.sha256`, `${digest}  ${apk}\n`);
  const notes = env.NOTES ? JSON.parse(env.NOTES) : { he: env.BETA_HE, en: env.BETA_EN };
  const body = changelog(notes, env.GITHUB_SHA);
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
  const published = JSON.parse(run('gh', 'api', `${repo}/releases/tags/${release.tag}`));
  if (!published.prerelease || published.draft || published.body.trim() !== body.trim())
    throw new Error('Inspect existing GitHub release and assets before retrying');
  verifyAssets(published, apk, digest);
  writeFileSync(
    `${dir}/release.json`,
    JSON.stringify({
      ...release,
      source: env.GITHUB_SHA,
      id: published.id,
      apk,
      digest,
      notes,
      receipts,
    }),
  );
}
