import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile, realpath, stat } from 'node:fs/promises';
import { isAbsolute, relative, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { batch } from 'reylo';
import { text } from '../src/http.ts';
import importRevision from '../src/queries/dictionary/import-revision.sql';
import importTerm from '../src/queries/dictionary/import-term.sql';

export const dictionaryHash = (value: string) => createHash('sha256').update(value).digest('hex');
const digest = (value: unknown) => dictionaryHash(JSON.stringify(value));
function record(value: unknown): Record<string, unknown> {
  assert.ok(value && typeof value === 'object' && !Array.isArray(value), 'Expected object');
  return value as Record<string, unknown>;
}
function fields(value: unknown) {
  return Object.fromEntries(
    Object.entries(record(value)).map(([key, raw]) => {
      const field = record(raw);
      const keys = Object.keys(field);
      assert.equal(keys.length, 1, 'Unexpected Firestore value');
      assert.ok(
        keys[0] === 'stringValue' || keys[0] === 'booleanValue',
        'Unexpected Firestore type',
      );
      return [key, field[keys[0]!]];
    }),
  );
}
function wholeTerm(value: Record<string, unknown>) {
  // Validate with the live boundary, preserving exact legacy text (including whitespace).
  text(value.name, 200);
  text(value.definition, 4000, { multiline: true });
  assert.ok((value.name as string).length <= 200 && (value.definition as string).length <= 4000);
  return { name: value.name as string, definition: value.definition as string };
}
type Term = ReturnType<typeof wholeTerm>;
type SourceRow = {
  id: string;
  sourceHash: string;
  published: Term | null;
  proposal: Term | null;
  proposalHash: string | null;
  category: 'new' | 'name' | 'definition' | 'both' | null;
};
export function inspectDictionary(source: string, project: string) {
  const input = record(JSON.parse(source));
  assert.equal(input.project, project, 'Project mismatch');
  assert.equal(typeof input.readTime, 'string');
  const snapshotTime = Date.parse(input.readTime as string);
  assert.ok(Number.isSafeInteger(snapshotTime) && snapshotTime >= 0 && snapshotTime <= Date.now());
  assert.ok(Array.isArray(input.pages), 'Expected scoped Firestore list pages');
  assert.ok(input.pages.length > 0, 'Missing export pages');
  for (let index = 0; index < input.pages.length; index++) {
    assert.equal(
      Boolean(record(input.pages[index]).nextPageToken),
      index < input.pages.length - 1,
      'Incomplete export pagination',
    );
  }
  const prefix = `projects/${project}/databases/(default)/documents/dictionary/`;
  const rows: SourceRow[] = [];
  const malformed: { id: string; issue: string }[] = [];
  const seen = new Set<string>();
  let keyMismatches = 0,
    surroundingWhitespace = 0;
  for (const page of input.pages) {
    const documents = record(page).documents ?? [];
    assert.ok(Array.isArray(documents));
    for (const raw of documents) {
      const document = record(raw);
      assert.ok(
        typeof document.name === 'string' && document.name.startsWith(prefix),
        'Unscoped document',
      );
      const id = document.name.slice(prefix.length);
      assert.equal(text(id, 200), id, 'Invalid document ID');
      assert.ok(
        id.length > 0 && id.length <= 200 && !id.includes('/') && !seen.has(id),
        'Invalid/duplicate document ID',
      );
      seen.add(id);
      try {
        const value = fields(document.fields);
        assert.ok(
          Object.keys(value).every((key) =>
            ['key', 'approved', 'name', 'definition', 'newName', 'newDefinition'].includes(key),
          ),
          'Unknown fields',
        );
        assert.equal(typeof value.approved, 'boolean', 'Missing approval flag');
        assert.equal(typeof value.key, 'string', 'Invalid embedded key');
        if (value.key !== id) keyMismatches++;
        const original = wholeTerm(value);
        const changedName = Object.hasOwn(value, 'newName');
        const changedDefinition = Object.hasOwn(value, 'newDefinition');
        assert.ok(
          value.approved || (!changedName && !changedDefinition),
          'Unapproved entry with edit fields requires manual mapping',
        );
        const category = value.approved
          ? changedName
            ? changedDefinition
              ? 'both'
              : 'name'
            : changedDefinition
              ? 'definition'
              : null
          : 'new';
        const proposal = category
          ? wholeTerm({
              name: changedName ? value.newName : original.name,
              definition: changedDefinition ? value.newDefinition : original.definition,
            })
          : null;
        for (const item of [original, ...(proposal ? [proposal] : [])])
          surroundingWhitespace +=
            Number(item.name !== item.name.trim()) +
            Number(item.definition !== item.definition.trim());
        rows.push({
          id,
          sourceHash: digest(document),
          published: value.approved ? original : null,
          proposal,
          proposalHash: proposal ? digest([id, proposal]) : null,
          category,
        });
      } catch {
        malformed.push({
          id,
          issue: 'Invalid fields/types/text or ambiguous legacy mapping; inspect private source',
        });
      }
    }
  }
  rows.sort((a, b) => a.id.localeCompare(b.id, 'en'));
  assert.ok(seen.size > 0, 'Refusing an empty dictionary export');
  return {
    project,
    sourceSha256: dictionaryHash(source),
    snapshotTime,
    rows,
    malformed,
    summary: {
      documents: seen.size,
      published: rows.filter((row) => row.published).length,
      pendingNew: rows.filter((row) => row.category === 'new').length,
      pendingName: rows.filter((row) => row.category === 'name').length,
      pendingDefinition: rows.filter((row) => row.category === 'definition').length,
      pendingBoth: rows.filter((row) => row.category === 'both').length,
      malformed: malformed.length,
      keyMismatches,
      surroundingWhitespace,
    },
  };
}

type Selection = {
  sourceSha256: string;
  reviewedBy: string;
  accepted: { id: string; proposalHash: string }[];
};
type Snapshot = Term & {
  term_id: string;
  revision_id: string;
  base_revision_id: string | null;
  approved_by: string | null;
  published_at: number;
};
export function prepareDictionaryIngestion(source: string, project: string, selection?: Selection) {
  const inspected = inspectDictionary(source, project);
  assert.equal(
    inspected.malformed.length,
    0,
    'Resolve malformed source before planning any import',
  );
  const accepted = new Map<string, string>();
  if (selection) {
    assert.deepEqual(Object.keys(selection).sort(), ['accepted', 'reviewedBy', 'sourceSha256']);
    assert.equal(selection.sourceSha256, inspected.sourceSha256, 'Review source changed');
    text(selection.reviewedBy, 128);
    assert.ok(Array.isArray(selection.accepted));
    for (const item of selection.accepted) {
      assert.deepEqual(Object.keys(item).sort(), ['id', 'proposalHash']);
      assert.ok(!accepted.has(item.id), 'Duplicate selection');
      const row = inspected.rows.find((row) => row.id === item.id);
      assert.ok(
        row?.proposal && row.proposalHash === item.proposalHash,
        'Unknown or stale reviewed proposal',
      );
      accepted.set(item.id, item.proposalHash);
    }
  }
  const snapshots: Snapshot[] = [];
  for (const row of inspected.rows) {
    const key = digest([project, row.id]);
    const initial = `legacy-dictionary:${key}`;
    if (row.published)
      snapshots.push({
        ...row.published,
        term_id: row.id,
        revision_id: initial,
        base_revision_id: null,
        approved_by: null,
        published_at: inspected.snapshotTime,
      });
    if (accepted.has(row.id))
      snapshots.push({
        ...row.proposal!,
        term_id: row.id,
        revision_id: `legacy-dictionary-reviewed:${key}`,
        base_revision_id: row.published ? initial : null,
        approved_by: selection!.reviewedBy,
        published_at: Date.now(),
      });
  }
  return {
    version: 1,
    project,
    sourceSha256: inspected.sourceSha256,
    summary: {
      ...inspected.summary,
      acceptedProposals: accepted.size,
      excludedProposals: inspected.rows.filter((r) => r.proposal).length - accepted.size,
    },
    snapshots,
  };
}
export type DictionaryImportPlan = ReturnType<typeof prepareDictionaryIngestion>;

/** Caller supplies an explicitly selected database and the independently reviewed plan hash. */
export async function applyDictionaryIngestion(
  db: D1Database,
  plan: DictionaryImportPlan,
  expectedSha256: string,
) {
  assert.equal(digest(plan), expectedSha256, 'Reviewed plan changed');
  assert.equal(plan.version, 1);
  const statements: Parameters<typeof batch>[1][number][] = [];
  for (const snapshot of plan.snapshots) {
    wholeTerm(snapshot);
    statements.push(importRevision.bindParams(snapshot), importTerm.bindParams(snapshot));
  }
  if (statements.length) await batch(db, statements);
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({
      options: {
        input: { type: 'string' },
        project: { type: 'string' },
        out: { type: 'string' },
        selection: { type: 'string' },
      },
    });
    assert.ok(
      values.input && values.project && values.out && isAbsolute(values.out),
      'Require --input --project --out /private/directory',
    );
    const output = await realpath(values.out);
    const root = await realpath(resolve(import.meta.dirname, '../../..'));
    assert.ok(relative(root, output).startsWith('../'), 'Keep private data outside repository');
    assert.equal((await stat(output)).mode & 0o777, 0o700, 'Output directory must be 0700');
    assert.equal((await stat(values.input)).mode & 0o777, 0o600, 'Source must be 0600');
    const source = await readFile(values.input, 'utf8');
    const inspected = inspectDictionary(source, values.project);
    const review = {
      sourceSha256: inspected.sourceSha256,
      summary: inspected.summary,
      malformed: inspected.malformed,
      proposals: inspected.rows
        .filter((r) => r.proposal)
        .map(({ id, category, published, proposal, proposalHash }) => ({
          id,
          category,
          published,
          proposal,
          proposalHash,
        })),
    };
    await writeFile(resolve(output, 'review.json'), JSON.stringify(review, null, 2), {
      mode: 0o600,
      flag: 'wx',
    });
    await writeFile(
      resolve(output, 'review.md'),
      [
        '# Legacy dictionary proposals — manual review',
        `Source SHA-256: \`${review.sourceSha256}\``,
        'Nothing below is accepted automatically. Choose source IDs explicitly; the proposal hash binds the reviewed whole-term values. No submitter metadata is included.',
        ...review.proposals.map(
          (proposal, index) =>
            `## ${index + 1}. ${proposal.category}\n\n\`\`\`json\n${JSON.stringify(proposal, null, 2)}\n\`\`\``,
        ),
      ].join('\n\n') + '\n',
      { mode: 0o600, flag: 'wx' },
    );
    if (values.selection)
      assert.equal((await stat(values.selection)).mode & 0o777, 0o600, 'Selection must be 0600');
    const selection = values.selection
      ? (JSON.parse(await readFile(values.selection, 'utf8')) as Selection)
      : undefined;
    const plan = prepareDictionaryIngestion(source, values.project, selection);
    await writeFile(resolve(output, 'plan.json'), JSON.stringify(plan, null, 2), {
      mode: 0o600,
      flag: 'wx',
    });
    console.log(
      JSON.stringify({
        ...plan.summary,
        sourceSha256: plan.sourceSha256,
        planSha256: digest(plan),
        productionWrites: false,
      }),
    );
  } catch {
    console.error(
      'Dictionary preparation failed; inspect private input and output permissions. No production writes.',
    );
    process.exitCode = 1;
  }
}
