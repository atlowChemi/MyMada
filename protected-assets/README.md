# Protected assets

Repository-managed files delivered through authenticated backend endpoints.
These files are visible in this public repository; “protected” refers to runtime
delivery, not source secrecy. Do not store credentials here.

## Dispatch configuration

Edit `dispatch-v1.json` through a PR. `phones` is a dictionary keyed by stable
region IDs, not a positional array. Keep the keys unchanged; JSON ordering is
irrelevant. Each value must be an E.164 number.

| Key | Region |
| --- | --- |
| jerusalem | ירושלים |
| ayalon | איילון |
| asher | אשר |
| gilboa | גלבוע |
| dan | דן |
| yarden | ירדן |
| yarkon | ירקון |
| carmel | כרמל |
| lachish | לכיש |
| negev | נגב |
| sharon | שרון |
| moked4 | מוקד 4 |

GitHub Actions (`assets.yml`) validates changes on PRs alongside public assets.
After merge to `master`, it publishes this JSON to the private
`mymada-backend-production-dispatch-config` bucket, and verifies byte-for-byte
delivery through the S3 API. README files are not uploaded.
Same-repository PRs perform a read-only dry run using `r2-preview`; production
publishing uses `r2-production`, independently of backend deployment. Both reuse
the public-assets R2 key secrets, with the dispatch bucket added to their scope
(read-only for preview, read/write for production).
Failed uploads/read-back checks fail deployment and can be retried by manually
running the Assets workflow on `master`.

The app fetches `/api/dispatch/configuration`; the endpoint authorizes access and
returns an ETag for conditional background refresh. Keep R2 public access disabled.
