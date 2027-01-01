import {
  outstanding,
  periodCounts,
  readReport,
  reportDue,
  reportHealth,
  saveReport,
} from '@mymada/db/alerts';
import { batch } from 'reylo';
import type { Report } from './providers.ts';

const period = 48 * 60 * 60_000;
const utc = (ms: number | null | undefined) =>
  ms == null ? 'unavailable' : new Date(ms).toISOString();

export async function snapshot(DB: D1Database) {
  const now = Date.now();
  const end = now - (now % period);
  const due = await reportDue.run(DB, { end });
  if (!due) return;
  const start = end - period;
  const skipped = due.previous == null ? 0 : (start - due.previous) / period;
  const [counts, open, health] = await batch(DB, [
    periodCounts.bindParams({ start, now }),
    outstanding.bindParams({}),
    reportHealth.bindParams({}),
  ]);
  const channels = ['email', 'fcm'].map((channel) => {
    const row = health.find((h) => h.channel === channel);
    const failed = row?.failed_at != null && row.failed_at >= (row.accepted_at ?? 0);
    const status = row?.outage_id
      ? 'outage'
      : failed
        ? 'attention'
        : (row?.report_at ?? 0) < start
          ? 'unavailable'
          : 'accepted';
    return {
      status,
      line: `${channel}: ${status}; last acceptance ${utc(row?.accepted_at)}; prior report ${utc(row?.report_at)}; last failure ${row?.failure ? `${row.failure} at ${utc(row.failed_at)}` : 'none recorded'}`,
    };
  });
  const has = (status: string) => channels.some((c) => c.status === status);
  let severity: Report['severity'] = 'healthy';
  if (open.total || has('outage')) severity = 'critical';
  else if (counts?.stale_removed == null || has('unavailable')) severity = 'unavailable';
  else if (
    skipped ||
    has('attention') ||
    counts.email_failures ||
    counts.fcm_failures ||
    counts.other_failures ||
    counts.dlq ||
    health.some((h) => (h.failed_at ?? 0) >= start)
  )
    severity = 'attention';
  const body = [
    `MyMada notification status: ${severity}`,
    `UTC interval [${utc(start)}, ${utc(end)})`,
    `Earlier windows skipped: ${skipped}`,
    ...(counts
      ? [
          `Resend accepted (activation and invitation): ${counts.email}; successful retries: ${counts.email_retries}`,
          `FCM accepted (activation and chat): ${counts.fcm}; successful retries: ${counts.fcm_retries}`,
          `Stale FCM tokens removed (activation and chat): ${counts.stale_removed ?? 'unavailable'}`,
          `Final failures: email ${counts.email_failures}, FCM ${counts.fcm_failures}, unknown ${counts.other_failures}`,
          `DLQ observed: ${counts.dlq}; resolved: ${counts.resolved}; dismissed: ${counts.dismissed}`,
        ]
      : ['Period counts unavailable: incomplete measurement coverage.']),
    'Admin review push acceptances unavailable. Provider acceptance does not prove delivery, display or reading.',
    `Open incidents (all ages) at ${utc(now)}: ${open.total}`,
    ...channels.map((c) => c.line),
    `Next report expected: ${utc(end + period)}`,
  ].join('\n');
  // The unique window and its fanout commit together. A racing snapshot loses.
  await saveReport.run(DB, { end, now, id: crypto.randomUUID(), severity, body });
}

export async function report(DB: D1Database, id: string): Promise<Report | null> {
  const row = await readReport.run(DB, { id });
  // The database CHECK constraint limits severity to the four AlertHint values.
  return row && { severity: row.severity as Report['severity'], text: row.body };
}
