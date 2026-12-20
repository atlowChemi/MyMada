import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, realpath, writeFile } from 'node:fs/promises';
import { dirname, isAbsolute, relative, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import { legacyIdentity } from '../src/chat.ts';
import { planStatement } from './plan-statement.ts';
import importRoom from '../src/queries/chat/import-room.sql';
import importMessage from '../src/queries/chat/import-message.sql';
import importReceipt from '../src/queries/chat/import-receipt.sql';

const hash = (value: string) => createHash('sha256').update(value).digest('hex');
function record(value: unknown): Record<string, unknown> {
  assert.ok(value && typeof value === 'object' && !Array.isArray(value), 'Invalid legacy record');
  return value as Record<string, unknown>;
}
function timestamp(value: unknown): number | null {
  if (value == null) return null;
  // Native writes milliseconds. Do not guess units or invent missing timestamps.
  assert.ok(
    typeof value === 'number' && Number.isSafeInteger(value) && value >= 0,
    'Unknown legacy timestamp',
  );
  return value;
}
function optionalText(value: unknown) {
  assert.ok(value == null || typeof value === 'string', 'Unknown legacy text');
  return value == null ? null : (value as string);
}

/** Offline-only plan. Import receipts also protect against reimport after purge. */
export function prepareChatIngestion(input: unknown, now = Date.now()) {
  const statements: ReturnType<typeof planStatement>[] = [];
  let rooms = 0,
    messages = 0,
    missingTimes = 0;
  const remember = (id: string, values: (string | number | null)[]) =>
    statements.push(
      planStatement(importReceipt.bindParams({ id, hash: hash(JSON.stringify(values)) })),
    );
  for (const [identity, value] of Object.entries(record(input))) {
    legacyIdentity(identity);
    const source = record(value);
    const legacyHash = hash(identity);
    const roomId = `legacy:${legacyHash}`;
    assert.ok(
      source.SeenByAdmin == null || typeof source.SeenByAdmin === 'boolean',
      'Unknown legacy seen flag',
    );
    const name = optionalText(source.Name);
    const lastSent = timestamp(source.LastSent);
    const seen = source.SeenByAdmin == null ? null : source.SeenByAdmin ? 1 : 0;
    statements.push(
      planStatement(importRoom.bindParams({ id: roomId, name, now, lastSent, seen, legacyHash })),
    );
    // Preserve the original receipt order; the import wall clock is not source data.
    remember(roomId, [roomId, name, lastSent, seen, legacyHash]);
    rooms++;
    for (const [key, raw] of Object.entries(source)) {
      if (['Name', 'LastSent', 'SeenByAdmin'].includes(key)) continue;
      legacyIdentity(key);
      const message = record(raw);
      assert.ok(
        Object.keys(message).every((key) => ['sender', 'msg', 'time', 'WhatsApp'].includes(key)),
        'Unknown legacy message fields; review before import',
      );
      assert.ok(
        typeof message.sender === 'string' && typeof message.msg === 'string',
        'Malformed legacy message',
      );
      assert.ok(
        message.WhatsApp == null || typeof message.WhatsApp === 'boolean',
        'Unknown legacy WhatsApp flag',
      );
      const time = timestamp(message.time);
      assert.ok(
        message.sender === identity || message.sender === 'admin',
        'Unknown legacy sender; review before import',
      );
      const kind = message.sender === identity ? 'installation' : 'admin';
      if (time === null) missingTimes++;
      const id = `legacy:${hash(JSON.stringify([identity, key]))}`;
      statements.push(
        planStatement(
          importMessage.bindParams({
            id,
            roomId,
            text: message.msg,
            kind,
            time,
            sender: message.sender,
            key,
          }),
        ),
      );
      remember(id, [id, roomId, message.msg, kind, time, message.sender, key]);
      messages++;
    }
  }
  return { statements, summary: { rooms, messages, missingTimes } };
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({
      options: { input: { type: 'string' }, out: { type: 'string' } },
    });
    assert.ok(
      values.input && values.out && isAbsolute(values.out),
      'Required --input export.json --out /private/path/plan.json',
    );
    const parent = await realpath(dirname(values.out));
    const root = await realpath(resolve(import.meta.dirname, '../../..'));
    assert.ok(relative(root, parent).startsWith('../'), 'Keep private plans outside repository');
    const source = await readFile(values.input, 'utf8');
    const plan = prepareChatIngestion(JSON.parse(source));
    await writeFile(
      resolve(parent, values.out.split('/').at(-1)!),
      JSON.stringify(
        {
          ...plan,
          sourceSha256: hash(source),
        },
        null,
        2,
      ),
      { mode: 0o600, flag: 'wx' },
    );
    console.log(JSON.stringify({ ...plan.summary, productionWrites: false }));
  } catch {
    console.error('Chat import preparation failed; inspect the private source locally.');
    process.exitCode = 1;
  }
}
