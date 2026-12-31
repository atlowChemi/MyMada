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

The HTML is the existing privacy policy, not newly authored terms. Both versions
load external CSS from `www.freeprivacypolicy.com`; Hebrew also imports the Heebo
font through `fonts.googleapis.com`. There are no relative asset references.
External styling, Google policy links, the contact mail link and the existing
inline script are preserved. This copy does not make those external dependencies
offline or independently hosted.

## R2 migration status

Target: `mymada-assets`, served at `https://assets.mymada.atlow.dev/`.
The bucket, custom domain and scoped CI credentials are configured. Production
publishing and unauthenticated HTTPS byte/content-type verification passed for
all five files on 2026-12-09.
Only the reviewed public assets above belong in this publishing directory;
this is not an export or classification of the entire Firebase bucket.

The Android app reads PDFs and bilingual privacy HTML from this hostname. PDF
downloads use HTTPS with 30-second connection/read timeouts and reject non-200
responses (including redirects) and truncated bodies. Downloads are streamed to
the existing temporary file, validated with PdfRenderer, then atomically installed.
Existing app-private document filenames and cached copies are retained.
Cancellation is checked between reads; a blocked read is bounded by its timeout.

Cloudflare Configuration Rules must disable `email_obfuscation` for
`http.host eq "assets.mymada.atlow.dev"` so privacy HTML is served without email
rewriting or injected scripts. The deployed rule is `15f914eaecb6477fac42e4f7e22d8363`
in ruleset `660534030c6c46128c7883e35e5ca3b7`.

Keep the Firebase originals available for older app releases.

## Remote Config and download analytics

Firebase Remote Config parameter `public_assets_base_url` can override the origin
for both PDFs and privacy HTML without releasing the app. Set it to an HTTPS
origin such as `https://assets.mymada.atlow.dev` (optional trailing slash; no path,
credentials, query, fragment or nonstandard port). Missing/invalid values fall
back to that baked-in origin. Publish a parameter change in Firebase Console.
The app fetches/activates asynchronously at startup, using the SDK's default
12-hour minimum fetch interval; the last activated value persists offline.
Changes apply to subsequent URL lookups, not already open pages/downloads.
Keep the old host available during rollout and retain identical object names.
Cached PDFs remain usable and are not invalidated by a hostname change.

The existing Firebase Analytics SDK receives:

| Event | Parameters |
| --- | --- |
| `document_cache_hit` | `file_name`, `bytes` |
| `document_download` | `file_name`, `result` (`success`, `failure`, `cancelled`), `reason` (`missing`, `corrupt_cache`, `retry`, `refresh`), `bytes`, `duration_ms`, failure-only `failure_category` (`timeout`, `network`, `http`, `incomplete`, `storage`, `validation`) |
| `document_render` | `file_name`, `result` (`success`, `failure`), `duration_ms`, failure-only `failure_category` (`io`, `renderer`) |

A successful download event is recorded only after PDF validation and cache
replacement. Failed/cancelled attempts report bytes written before cleanup.
Retry and Refresh identify the button used, even when a saved copy remains visible.
Render measures the first completed page-zero raster attempt per loaded copy,
not reading or visibility. Page retries, scrolling and zoom add no events.
These events cover PDF reads, not WebView HTML/subresource requests. Telemetry
errors cannot prevent reading or saving documents.

Use Analytics custom dimensions for `file_name`, `result`, `reason`, `failure_category` and custom
metrics for `bytes`/`duration_ms` if needed in reports. Analytics supplies device,
app-version and pseudonymous app-instance context; no hardware ID, FCM token,
contact details or full URL is added. BigQuery's `user_pseudo_id` supports
per-installation analysis when export is enabled. Events are best-effort and may
arrive late offline; compare cache-hit and download events rather than inferring
cache success from the absence of downloads. Console parameter publication,
custom report definitions and BigQuery export are separate configuration steps.

## GitHub Actions publishing

`.github/workflows/assets.yml` runs on public/protected asset and workflow changes.
It also validates and publishes `protected-assets/dispatch-v1.json` to its separate
private bucket; see `protected-assets/README.md`. Both use the existing asset
preview/production environments.
Every PR computes SHA-256 hashes in the CI log and parses the PDFs. Same-repo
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
Under the publication lock it compares the validated inputs with current `master`.
Unrelated merges allow sync to continue. Changed inputs skip the stale upload
and leave publication to the newer matching run.
Manual dispatch on `master` can retry publishing. Remote files are never deleted.
The preview checks credentials, bucket reads and planned changes, but cannot prove
write permissions or validate post-upload public HTTPS delivery.

Add or replace public files directly in `public-assets/`; there is no checksum
manifest to maintain. Rclone computes its own checksums for change detection and
compares downloaded bytes after publishing.
