# Public assets

`public-assets/` contains the five public Firebase Storage objects referenced by
the Android app, copied without content changes on 2026-12-09. These are publishing
sources, not bundled Android resources.

| Object | Bytes | Content type | PDF pages |
| --- | ---: | --- | ---: |
| `bls[1].pdf` | 6,431,628 | `application/pdf` | 137 |
| `als[1].pdf` | 14,183,341 | `application/pdf` | 290 |
| `kuntres.pdf` | 2,484,955 | `application/pdf` | 30 |
| `privacy.html` | 9,953 | `text/html` | — |
| `privacy-en.html` | 9,656 | `text/html` | — |

Source bucket: `project-3918384647339420127.appspot.com`.
Each object was downloaded successfully without authentication or a bearer token:
`https://firebasestorage.googleapis.com/v0/b/project-3918384647339420127.appspot.com/o/<URL-encoded-object>?alt=media`.
The PDFs passed macOS PDFKit parsing with nonzero page counts and no encryption.
Android rendering verification remains required.

Verify the checked-in copies from the repository root:

```sh
shasum -a 256 -c docs/public-assets.sha256
```

The HTML is the existing privacy policy, not newly authored terms. Both versions
load external CSS from `www.freeprivacypolicy.com`; Hebrew also imports the Heebo
font through `fonts.googleapis.com`. There are no relative asset references.
External styling, Google policy links, the contact mail link and the existing
inline script are preserved. This copy does not make those external dependencies
offline or independently hosted.

## R2 migration status

Target: `mymada-assets`, served at `https://assets.mymada.atlow.dev/`.
The bucket and custom-domain attachment have been created. Domain/TLS readiness,
uploads, publishing credentials and app URL changes are still pending.
Only the reviewed public assets above belong in this publishing directory;
this is not an export or classification of the entire Firebase bucket.

Next steps for the draft PR:

- Configure bucket-scoped CI credentials.
- Validate files before publishing and verify downloaded R2 bytes/content types.
- Update PDF downloads and bilingual privacy URLs in the app.
- Verify first download, cached/offline reuse, refresh/failure recovery and policy rendering.

Keep the Firebase originals available for older app releases.

## GitHub Actions publishing

`.github/workflows/public-assets.yml` runs on asset, checksum manifest and workflow
changes. Every PR validates the complete manifest and parses the PDFs. Same-repo
PRs also run `rclone copy --checksum --dry-run` against R2. Fork PRs run validation
only because they cannot receive credentials.

Configure these GitHub environments with distinct R2 S3 credentials, scoped to
`mymada-assets` only:

| Environment | R2 permission | Environment secrets |
| --- | --- | --- |
| `r2-preview` | Object Read only | `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` |
| `r2-production` | Object Read & Write | `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY` |

Restrict `r2-production` to the `master` branch. The preview environment must allow
pull-request merge refs. Never place write credentials in the preview environment.
The workflow uses `pull_request`, not `pull_request_target`.

On a matching push to `master`, the workflow uploads only changed files, then
downloads them for integrity comparison using `rclone check --one-way --download`.
Manual dispatch on `master` can retry publishing. Remote files are never deleted.
The preview checks credentials, bucket reads and planned changes, but cannot prove
write permissions or validate post-upload public HTTPS delivery.

When replacing a file, update its SHA-256 in `docs/public-assets.sha256` in the same
PR. Add new public files to that manifest too; unlisted files fail validation.
