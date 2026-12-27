# Repository workflow

- Use the [GitHub project's execution order](https://github.com/users/atlowChemi/projects/1)
  and issue prerequisites. The project is the roadmap; do not create a duplicate
  roadmap issue or silently skip prerequisites.
- Work in small, coherent PRs and ask the maintainer before merging. Update issue
  checklists from verified evidence; use `Fixes #N` only when that issue's scope
  is complete. Partial slices use `Refs #N`.
- Every PR description must pass **Release notes**. For internal changes use
  `<!-- internal-only -->` alone on its own line. For user-facing changes end
  the description with one hidden footer as below. Keep only the relevant
  app pairs (`mymada` and/or `admin`), both languages per app, one line of
  up to 500 characters per language. Do not wrap the footer in a code fence.

  ```html
  <!--
  release-notes:
  mymada-he: החיפוש מהיר יותר.
  mymada-en: Search is faster.
  admin-he: ניתן לסנן הצעות במילון.
  admin-en: You can filter dictionary proposals.
  -->
  ```

- After an approved merge, reconcile linked issues and project status. Close only
  fully completed scopes, add verification evidence, and mark completed items Done;
  `Refs #N` does not close an issue automatically.
- Push and open dependent PRs when authorized; merge approval is separate.
  Verify published-production parity per migrated screen (#35), not as a global
  implementation pause. Unresolved parity blocks the affected slice's acceptance.
- Preserve every existing feature family. When native and RN behavior disagree,
  use the assessment in #19 and ask about unresolved product behavior rather than
  treating a missing feature or an implementation bug as the specification.
- Add focused local tests alongside each migration. Update documentation only when
  its durable instructions change, not to narrate the implementation.
- Do not add Python tooling to this repository. Prefer Android/Kotlin tests and
  standard Android SDK/NDK tools. Do not introduce new Java application code.
- Keep Workers independent. Use `@mymada/notification-types` for queue contracts,
  `@mymada/common` for domain logic and `@mymada/db/<feature>` for typed queries
  (`packages/db/src/queries/<feature>/*.sql`). Providers belong in `services/notifications`.
  Use Reylo `.run()` or `batch()` with `.bindParams()` for atomic D1 operations.
- For D1 schema, query, sync or scheduling changes, use the
  [D1 efficiency skill](.agents/skills/d1-efficiency/SKILL.md). Review how reads
  and writes grow with unrelated data and idle traffic. Record material trade-offs
  in the PR; prefer one-off measurements over fixed cost or query-plan assertions.
- Avoid positional boolean mode flags. Prefer named options where supported:
  TypeScript `{ multiline = false }: { multiline?: boolean } = {}` and calls
  with `{ multiline: true }`; use named arguments in Kotlin.

## Verification and device work

- Verify affected Android lanes with `git diff --name-only --no-renames -z origin/master...HEAD |
  ruby .github/scripts/select-android-lanes.rb --paths origin/master` (use the PR parent for stacks).
  For new shared components, changed consumers or new test assignments, update the owning
  `.github/android-lanes/<feature>.yml` with `sources` → `targets`, `helpers` → test
  classes, `checks` → expected test consumers, `references` → definition and caller
  files for shared symbols, or `include` for device groups. Reuse
  existing mappings when coverage already fits. Run selector `--self-test` and
  `ruby .github/scripts/check-test-assignments.rb`. Unknown paths require full coverage.
- Investigate failed PR checks proactively: inspect the failed job and available
  reports before retrying. Record the failure and retry outcome rather than
  presenting a green rerun as evidence that the original failure was fixed.
- Distinguish automated coverage from manual phone acceptance. Activity recreation
  is not proof of OS process-death recovery; record unperformed checks explicitly.
- When updating the maintainer's phone, preserve app data and permissions. Do not
  uninstall or clear data to install a build without explicit approval. State which
  revision was installed; later commits have not been tested on that phone.
- The maintainer's phone can reject ADB permission/app-op changes. If it does, ask
  for the manual Settings change and verify the resulting grants read-only.

## Documentation policy

- Put test commands/results, CI investigations, screenshots and acceptance receipts
  in the owning PR or issue, not a repository-wide testing journal. Do not recreate
  `docs/TESTING.md` or move its chronology into another file.
- Keep `AGENTS.md` for short, durable instructions and non-obvious pitfalls.
  Do not append per-PR summaries, run IDs, completed-work logs or inventories that
  agents can read from code, tests and workflow configuration.

## Local testing pitfalls

- Checked-in Firebase configuration connects to production; demo ads and injected
  callbacks do not isolate SDK traffic. Run automated app checks on an owned,
  disposable emulator with host isolation established before boot and guest IPv4
  and IPv6 OUTPUT blocked before app launch. Wi-Fi/data toggles are insufficient.
  `.github/scripts/emulator-smoke.sh isolate` modifies the host and SDK executable:
  use it only on disposable CI runners, never a shared workstation.
- Use existing client injection seams for offline checks. Never approve a real
  SMS composer or fabricate backend unread data. Live-service checks need separately
  authorized nonproduction services/accounts; fake callbacks prove client behavior only.
- For local Gradle builds use `--max-workers=2 '-Dorg.gradle.jvmargs=-Xmx3g'`.
  Local release builds exclude only `:app:uploadCrashlyticsMappingFileRelease`;
  use a 4g heap if R8 needs it. Disposable signing does not prove Play upgrade compatibility.
- Select focused instrumentation with `-e class <fully-qualified-Class#method>`;
  do not run the entire connected suite for one check. On API37,
  `--no-window-animation` avoids invisible Dim Layer touch interference, but does
  not establish animated-window visual acceptance.
- Permission tests must begin in their specified grant state; revoking runtime
  permission during instrumentation can kill its process. Grant listener access
  after instrumentation starts and revoke before teardown to avoid stale API24 binds.
- Animated offline WebViews can prevent Espresso/ActivityScenario idle waits.
  Reuse existing main-thread/WebView visual callbacks and lifecycle-monitor waits;
  wait for actual window focus before Back or input, rather than adding sleeps or
  weakening assertions. Native editor IME tests need real View input, not just
  Compose semantics clicks.
- Keep installed-entry-point, receiver/widget and upgrade regressions even when
  their names refer to retired RN migration work. They protect installed contracts.
- Match visual comparisons by artifact, state, locale, IME, orientation and actual
  font scale, then inspect the images. Native API24 Hebrew references can require
  system Hebrew, not just the app language. Semantics alone do not prove painting,
  window removal or spoken TalkBack output; audio writes do not prove audibility.
- Preserve needed CI failure artifacts before their short retention expires.
  Selected/omitted lanes and skipped JUnit cases are not execution evidence.
  Validate stack updates in batches: the emulator concurrency cap is per workflow.
- Treat SHA-verified hardlinked evidence archives as immutable; write fresh outputs
  rather than modifying their inodes. Restore shared-device settings after fixtures.
- If a Play commit response is lost, inspect Play before attempting another release.
  Upload validation, review submission, publication and Play-signed upgrades are
  separate outcomes.

## UI changes

- Keep translations in the existing locale `strings.xml` files, not a parallel
  translation mechanism or inline language branches.
