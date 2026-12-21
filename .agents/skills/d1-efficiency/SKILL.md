---
name: d1-efficiency
description: Design and review MyMada Cloudflare D1 access for low idle and per-user cost. Use for schema migrations, SQL, sync frequency, scheduled work, notification retries, caching, and investigations of D1 usage.
---

# Review D1 cost

Ask what happens if history grows tenfold while the requested page, active users
and due work stay the same. Start with the most frequent path, including the
case where there is nothing to return.

## Trace the work

- Follow the caller through both client and Worker. Count requests per action,
  queries per request, retries, fan-out and writes from triggers and indexes.
  Batching reduces round trips but does not eliminate the rows each statement reads.
- Separate idle schedules from client activity. Multiply cost per run by runs per
  day (1,440 for a minute schedule). Include empty polls and cold starts. Check
  whether an existing wake or a real connectivity transition can replace repeated
  polling while preserving offline recovery and reconciliation.

## Choose the access path

- D1 counts rows examined, including index entries. `LIMIT` bounds output, not
  the work before filtering or sorting. Start from the smallest relevant set:
  for example, locate admins directly instead of checking every volunteer's grants.
- Match indexes to equality filters, cursor range and ordering, including expressions
  and a stable tie-breaker. Check later pages, tied timestamps, sparse filters
  and empty results. A correlated lookup per returned room can be cheap; doing
  it for every room before sorting can dominate the request.
- For scheduled delivery, keep terminal history out of candidate and expiry scans.
  Consider partial indexes whose predicates match the query. Preserve leases,
  retry windows, resend eligibility, independent category limits and durable recovery.
- Compare extra writes with reads saved. For frequently read derived data, consider
  a D1 projection updated in the same transaction, including backfill, revocation,
  deletion and rollback. Keep authorization authoritative. Use KV only where the
  freshness contract allows it, such as versioned published pages with a D1 fallback.

## Check uncertain or high-frequency paths

Use `EXPLAIN QUERY PLAN` against the migrated local schema with the SQL SQLite
actually receives. Look for large scans, repeated inner searches and temporary
sorts. A scan of a small active subset may be fine; an indexed search can still
visit most of the history.

When needed, compare equivalent requests in disposable Miniflare D1. Keep results
fixed while varying unrelated history. Sum `meta.rows_read` and `meta.rows_written`
across statements, excluding fixture setup. Check that results and access rules
still agree. Use these observations for review rather than permanent thresholds.

For production investigations, use read-only `cf d1 insights databases` for totals
and `cf d1 insights queries` for sampled contributors over the same UTC window.
Compare Worker request counts, client versions and testing activity before attributing
a drop to SQL. Distinguish measured costs from projections and name any remaining
growth risk in the PR.
