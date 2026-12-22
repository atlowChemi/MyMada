import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ValidationRejection, type ValidateOperation } from '@syncular/server';
import { chatPartition, chatValidators } from '../src/chat-sync.ts';
import { dictionaryPartition, dictionaryValidators } from '../src/dictionary-sync.ts';

const unexpectedRead = () => assert.fail('Command validation should not read storage');
const read = {
  getRow: unexpectedRead,
  getRows: unexpectedRead,
  scanRows: unexpectedRead,
  scanRowsByIndex: unexpectedRead,
  queryAuthoritative: unexpectedRead,
};

for (const { domain, partition, validators, command } of [
  {
    domain: 'chat',
    partition: chatPartition,
    validators: chatValidators,
    command: { kind: 'open' },
  },
  {
    domain: 'dictionary',
    partition: dictionaryPartition,
    validators: dictionaryValidators,
    command: { kind: 'save', name: 'Term', definition: 'Definition' },
  },
]) {
  await test(`${domain} accepts only new commands owned by the actor in its partition`, () => {
    const table = `${domain}_commands`;
    const validate = validators[table];
    const ctx = { partition, actorId: 'owner', read };
    const row = { id: crypto.randomUUID(), owner_id: ctx.actorId, result: null, ...command };
    const op: ValidateOperation = { table, rowId: row.id, op: 'upsert', row, stored: undefined };
    const invalid = (error: unknown) =>
      error instanceof ValidationRejection && error.code === `${domain}.invalid_command`;

    assert.equal(validate(op, ctx), undefined);
    assert.throws(() => validate(op, { ...ctx, partition: 'other' }), invalid);
    assert.throws(() => validate({ ...op, row: undefined }, ctx), invalid);
    assert.throws(() => validate(op, { ...ctx, actorId: 'other' }), invalid);
    assert.throws(() => validate({ ...op, op: 'delete' }, ctx), invalid);
    assert.throws(() => validate({ ...op, stored: row }, ctx), invalid);
    assert.throws(() => validate({ ...op, row: { ...row, kind: 'unknown' } }, ctx), invalid);
  });
}
