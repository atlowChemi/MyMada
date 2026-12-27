export type Entry = { name: string; definition: string };
export type ReviewInput = { current: Entry | null; edits: Entry[] };
export type ReviewTarget = { term: string } | { suggestion: string };
export type Verdict = {
  recommendation: 'keep' | 'draft' | 'review';
  draft: Entry | null;
  reason: string | null;
  disagreement: boolean;
  suspicious: boolean;
};

// The consumer receives only text and an opaque, single-use write capability.
export interface ReviewStore {
  claim(target: ReviewTarget): Promise<{ claim: string; input: ReviewInput } | null>;
  finish(claim: string, verdict: Verdict): Promise<void>;
}

export function plain(value: unknown, max: number): value is string {
  return (
    typeof value === 'string' &&
    value.trim().length > 0 &&
    value.length <= max &&
    !/[\p{Cc}\p{Cf}]/u.test(value.replaceAll('\n', '')) &&
    !/https?:\/\/|www\./i.test(value)
  );
}

export function validVerdict(value: unknown): value is Verdict {
  if (!value || typeof value !== 'object') return false;
  const v = value as Verdict;
  if (
    Object.keys(v).length !== 5 ||
    (v.suspicious ? v.reason !== null : !plain(v.reason, 500)) ||
    typeof v.disagreement !== 'boolean' ||
    typeof v.suspicious !== 'boolean'
  )
    return false;
  if (v.recommendation === 'draft') {
    return (
      !v.suspicious &&
      !!v.draft &&
      Object.keys(v.draft).length === 2 &&
      plain(v.draft.name, 200) &&
      !v.draft.name.includes('\n') &&
      plain(v.draft.definition, 4000)
    );
  }
  return (
    v.draft === null &&
    (v.recommendation === 'review' || (!v.suspicious && v.recommendation === 'keep'))
  );
}
