export type Entry = { name: string; definition: string };
export type Published = Entry & { id: string; current_revision_id: string };
export type Catalog = { generation: number; terms: Published[] };
export type DuplicateCheck = {
  generation: number;
  complete: boolean;
  matches: {
    id: string;
    revision: string;
    exact: boolean;
    relation: 'same' | 'related' | 'uncertain' | 'unchecked';
  }[];
};

export function normalizedName(name: string) {
  return name
    .normalize('NFKC')
    .toLowerCase()
    .replace(/[\u0591-\u05bd\u05bf\u05c1\u05c2\u05c4\u05c5\u05c7]/gu, '')
    .replace(/[\s.״"'׳‐‑־–-]+/gu, '');
}

export function exactMatches(terms: Published[], proposal: Entry) {
  const name = normalizedName(proposal.name);
  return terms.filter((t) => name && normalizedName(t.name) === name);
}
export type ReviewInput = { current: Entry | null; edits: Entry[] };
export type ReviewTarget = { term: string } | { suggestion: string };
export type Verdict = {
  recommendation: 'keep' | 'draft' | 'review';
  draft: Entry | null;
  reason: string | null;
  disagreement: boolean;
  suspicious: boolean;
};

// Only new proposals need the public catalog. Never pass record IDs to models.
export interface ReviewStore {
  claim(
    target: ReviewTarget,
  ): Promise<{ claim: string; input: ReviewInput; catalog?: Catalog } | null>;
  finish(claim: string, verdict: Verdict, duplicates?: DuplicateCheck): Promise<void>;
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
