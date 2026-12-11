# Repository workflow

- Use the [GitHub project's execution order](https://github.com/users/atlowChemi/projects/1)
  and issue prerequisites. The project is the roadmap; do not create a duplicate
  roadmap issue or silently skip prerequisites.
- Work in small, coherent PRs and ask the maintainer before merging. Update issue
  checklists from verified evidence; use `Fixes #N` only when that issue's scope
  is complete. Partial slices use `Refs #N`.
- After an approved merge, reconcile linked issues and project status. Close only
  fully completed scopes, add verification evidence, and mark completed items Done;
  `Refs #N` does not close an issue automatically.
- Push and open dependent PRs when authorized; merge approval is separate.
  Verify published-production parity per migrated screen (#35), not as a global
  implementation pause. Unresolved parity blocks the affected slice's acceptance.
- Preserve every existing feature family. When native and RN behavior disagree,
  use the assessment in #19 and ask about unresolved product behavior rather than
  treating a missing feature or an implementation bug as the specification.
- Add focused local tests and update documentation alongside each migration.
- Do not add Python tooling to this repository. Prefer Android/Kotlin tests and
  standard Android SDK/NDK tools. Do not introduce new Java application code.

## Verification and device work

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

## UI changes

- Keep translations in the existing locale `strings.xml` files, not a parallel
  translation mechanism or inline language branches.
