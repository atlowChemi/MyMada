import { execFileSync } from 'node:child_process';
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { admin, highestCode, inspectPlay, myMada } from './play-preflight.mjs';
import { validateBuild } from './play-beta.mjs';
import { releaseNotes } from './release-notes.mjs';

const env = process.env;
const run = (cmd, ...args) => execFileSync(cmd, args, { encoding: 'utf8' }).trim();

export function betaTag(tag) {
  return tag.replace(/-build\.[1-9]\d*$/, '');
}

export function nextVersion(inventory, base, lastTag, publishedTags = []) {
  const isAdmin = inventory.packageName === admin;
  // Bootstrap from the last open beta until the first internal candidate lands.
  const internal = inventory.tracks.find((t) => t.track === 'internal')?.releases ?? [];
  const target = isAdmin || internal.length ? 'internal' : 'beta';
  const releases = inventory.tracks.find((t) => t.track === target)?.releases ?? [];
  if (
    releases.length !== 1 ||
    releases[0].status !== 'completed' ||
    releases[0].versionCodes?.length !== 1 ||
    inventory.tracks.some((t) => t.releases?.some((r) => r.status === 'draft'))
  )
    throw new Error(`Inspect Play: expected one completed ${target} release and no drafts`);
  const previousCode = releases[0].versionCodes[0];
  const expectedTag = isAdmin
    ? `admin-v${releases[0].name}-${previousCode}`
    : `v${releases[0].name}`;
  if (
    lastTag &&
    lastTag !== expectedTag &&
    (isAdmin || target !== 'internal' || lastTag !== `${expectedTag}-build.${previousCode}`)
  )
    throw new Error(
      'Play and the last testing tag disagree; reconcile the prior publication first',
    );
  const code = String(highestCode(inventory) + 1);
  let name = base;
  if (!isAdmin) {
    const previous = /^(\d+\.\d+\.\d+)-beta\.(\d+)$/.exec(releases[0].name);
    if (!previous) throw new Error('Unexpected candidate label; inspect Play');
    if (base.localeCompare(previous[1], 'en', { numeric: true }) < 0)
      throw new Error('Configured MyMada version is older than the current beta');
    // A published prerelease reserves its number even while Play reviews it.
    // Internal builds and Git tags alone never advance the public counter.
    const open = inventory.tracks.find((t) => t.track === 'beta')?.releases ?? [];
    const tags = [...publishedTags, ...open.map((r) => `v${r.name}`)];
    let latest = 0;
    for (const tag of tags) {
      const match = /^v(\d+\.\d+\.\d+)-beta\.(\d+)$/.exec(betaTag(tag));
      if (match?.[1] === base) latest = Math.max(latest, Number(match[2]));
    }
    name = `${base}-beta.${latest + 1}`;
  }
  validateBuild(isAdmin ? 'publish-admin' : 'publish-beta', code, name);
  return { code, name };
}

// Include missed/cancelled pushes since this app's last release. Both apps consume
// the three Android libraries. Start with the last master before automation.
const baseline = '6066313b81e45197bce0b81ebd55b715c8ebc92f';
export function inputs(app) {
  return [
    ...[
      `apps/${app}`,
      'packages/common-android',
      'packages/ui-android',
      'packages/syncular-android',
    ].flatMap((dir) => [
      `${dir}/src/main`,
      `${dir}/src/release`,
      `${dir}/build.gradle`,
      `${dir}/*.pro`,
    ]),
    'packages/syncular-android/bridge.c',
    'packages/syncular-android/build-native.sh',
    'packages/syncular-android/native-bundle.gradle',
    'packages/syncular-android/native/*.patch',
    ...(app === 'mymada' ? ['apps/mymada/google-services.json'] : []),
    'build.gradle',
    'settings.gradle',
    'gradle.properties',
    'gradle',
    'gradlew',
  ];
}

export function combineNotes(entries) {
  const join = (items) => ({
    he: items.map((entry) => entry.he).join('\n'),
    en: items.map((entry) => entry.en).join('\n'),
  });
  // Each PR already fits. Keep the same whole changes in both Play locales.
  let notes = { he: '', en: '' };
  for (let i = entries.length - 1; i >= 0; i--) {
    const next = join(entries.slice(i));
    if ([...next.he].length > 500 || [...next.en].length > 500)
      return { ...notes, full: join(entries), omitted: i + 1 };
    notes = next;
  }
  return notes;
}

export function select(app, command = run, recoverySource) {
  const pattern = app === 'admin' ? 'admin-v*-*' : 'v*-beta.*';
  const last = command(
    'git',
    'describe',
    '--first-parent',
    '--tags',
    '--match',
    pattern,
    '--always',
    '--abbrev=0',
    // The recovered release is already tagged. Find its predecessor.
    ...(recoverySource ? [`${recoverySource}^`] : []),
  );
  const since = last.startsWith(app === 'admin' ? 'admin-v' : 'v') ? last : baseline;
  const notes = changesSince(app, command, since, recoverySource ?? 'HEAD');
  if (!notes) return null;
  return {
    ...notes,
    lastTag: since === baseline ? (app === 'admin' ? 'admin-v2.0-13' : 'v4.0.0-beta.8') : since,
  };
}

export function productionChanges(source, command = run) {
  const tag = command(
    'git',
    'describe',
    '--first-parent',
    '--tags',
    '--match',
    'v[0-9]*',
    '--exclude',
    '*-*',
    '--always',
    '--abbrev=0',
    source,
  );
  // The first native release predates scoped PR notes.
  const since = /^v\d+\.\d+\.\d+$/.test(tag) && tag !== 'v3.5.7' ? tag : baseline;
  return { ...changesSince('mymada', command, since, source), since };
}

function changesSince(app, command, since, source) {
  const revisions = command(
    'git',
    'log',
    '--first-parent',
    '--format=%H',
    '--reverse',
    `${since}..${source}`,
    '--',
    ...inputs(app),
  );
  if (!revisions) return null;
  const notes = new Map();
  for (const sha of revisions.split('\n')) {
    const prs = JSON.parse(
      command('gh', 'api', `repos/${env.GITHUB_REPOSITORY}/commits/${sha}/pulls`),
    );
    // Stacked PRs can retain their original base even after landing on master.
    const merged = prs.filter((pr) => pr.merged_at);
    const exact = merged.filter((pr) => pr.merge_commit_sha === sha);
    const matches = exact.length ? exact : merged.filter((pr) => pr.base.ref === 'master');
    if (matches.length !== 1) throw new Error(`Cannot identify merged PR for ${sha}`);
    const pr = matches[0];
    const entry = releaseNotes(pr.body ?? '', { legacyApp: app })?.[app];
    if (entry) notes.set(pr.number, entry);
  }
  return {
    ...combineNotes([...notes.values()]),
    prs: [...notes.keys()],
  };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  if (process.argv[2] === 'select') {
    const notes = select(env.RELEASE_OPERATION === 'publish-admin' ? 'admin' : 'mymada');
    if (notes) {
      if (notes.omitted)
        console.log(
          `::notice::Play notes omit ${notes.omitted} older entries to fit both languages. All contributing PRs: ${notes.prs.join(', ')}`,
        );
      appendFileSync(env.GITHUB_OUTPUT, `notes=${JSON.stringify(notes)}\n`);
    } else console.log('No release inputs changed for this app.');
  } else {
    const isAdmin = env.PLAY_APP === 'admin';
    const file = `${env.RUNNER_TEMP}/version.json`;
    let version;
    if (env.GITHUB_RUN_ATTEMPT === '1') {
      const inventory = await inspectPlay(env.PLAY_ACCESS_TOKEN, isAdmin ? admin : myMada);
      const publishedTags = isAdmin
        ? []
        : run(
            'gh',
            'api',
            `repos/${env.GITHUB_REPOSITORY}/releases?per_page=100`,
            '--paginate',
            '--jq',
            '.[] | select(.prerelease and (.draft | not)) | .tag_name',
          ).split('\n');
      version = nextVersion(
        inventory,
        isAdmin ? env.ADMIN_VERSION : env.MYMADA_VERSION,
        env.LAST_TAG,
        publishedTags,
      );
      writeFileSync(file, JSON.stringify(version));
    } else {
      run(
        'gh',
        'run',
        'download',
        env.GITHUB_RUN_ID,
        '-n',
        `version-${env.PLAY_APP}`,
        '-D',
        env.RUNNER_TEMP,
      );
      version = JSON.parse(readFileSync(file));
      validateBuild(env.RELEASE_OPERATION, version.code, version.name);
    }
    appendFileSync(
      env.GITHUB_ENV,
      `RELEASE_VERSION_CODE=${version.code}\nPLAY_RELEASE_NAME=${version.name}\n`,
    );
  }
}
