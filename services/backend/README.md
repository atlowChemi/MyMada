# Backend foundation

Synthetic private-record sync for #8. No volunteer app consumes this service yet.

## Local checks

Use Node **26.15.0** and **pnpm 12.28.0** from the repository root:

```sh
pnpm install --frozen-lockfile
pnpm backend:check
pnpm backend:test
pnpm --filter @mymada/backend dev
```

`check` runs pinned **tsrs 7.1.0-rc.3**, not `tsc`. `test` builds with **cf 1.0.0**
and runs Node tests against the resulting Worker in Miniflare/workerd, using
isolated D1, R2 and SQLite Durable Objects. Tests generate disposable signing
keys and replace Google's JWKS response only in the test runtime. They never
call Firebase or provision remote resources.

## Identity and data contract

Firebase ID tokens are checked against Google's secure-token signing keys,
RS256, the configured project audience/issuer, subject, expiry, issuance and
authentication times. Anonymous Firebase users are valid identities. Token
claims do not grant approval or administrator privileges.

The server chooses partition `synthetic-v1` and derives the sole allowed
`owner_id` from the verified subject. Syncular checks old and new row scopes.
Client identity headers, requested scopes and row IDs do not grant authority.
The only table is `private_notes(id, owner_id, text)`, for synthetic data.
Each partition's Durable Object serializes D1 sync rounds. R2 holds private
bootstrap segments; it is separate from the public assets bucket.

Syncular 0.112.0 remains protocol-compatible with the standalone Android binding.
Its versioned `D1ServerStorage.ensureSchema`/`migrateSchema` owns internal SQL
migrations; the schema is versioned in `src/schema.ts`. The integration test
applies that migration twice before sending requests. There is no HTTP `/setup`
or admin endpoint. Product-table/data migrations belong here when introduced.

## Configuration and acceptance boundary

`development` and `staging` have separate Worker/database/bucket names.
The default build explicitly selects staging; production is not configured.
`cf build` validates locally without credentials or deployment.

Local checks cover forged/expired/wrong-project tokens, own-record push/pull,
cross-user creation/overwrite/delete/read attempts, wildcard requests and forged
internal headers. Scope resolution also refuses an expired authentication context.

This foundation is **not production authentication acceptance**: ID-token
signature validation does not check account disablement or refresh-token
revocation. Live revocation (including existing WebSockets), real Firebase
two-identity staging acceptance, token refresh, reconnect/conflict acceptance,
and deployment remain required. Historical ownership, volunteer approval and
admin policy are tracked in the existing feature issues. No legacy data migration
is included.

## Tooling decision

Use pnpm + Cloudflare `cf` with its Vite build adapter. `cf` delegates bundling;
the adapter produces deployable Build Output and supports explicit modes.
Type checking is a separate `tsrs` command.

- [Cloudflare CLI GA/recommended default, December 8, 2026](https://developers.cloudflare.com/changelog/post/2026-12-08-general-availability/)
- [`cf` build tools, modes and prebuilt deployments](https://developers.cloudflare.com/cf/projects/)
- [Void's Cloudflare integration](https://github.com/voidzero-dev/void/blob/main/docs/integrations/cloudflare.md)
- [`tsrs` installation and compatibility](https://github.com/oxc-project/tsrs)

Void supports Workers/D1/R2/Durable Objects and adds resource inference and
provisioning conventions. Direct `cf` configuration fits this standalone Syncular
service and its explicit staging resources. This is a fit decision, not a
measured reliability/performance comparison with Void.

Backend-only changes run `.github/workflows/backend.yml`. Android's lightweight
planner and aggregate check remain, but build, lint, JVM and emulator jobs skip.
Mixed changes retain Android selection; edits to the Android selector/workflow
itself still require full Android coverage.
