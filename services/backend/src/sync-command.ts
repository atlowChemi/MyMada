import type { ValidateContext, ValidateOperation } from '@syncular/server';

export function newCommandRow(op: ValidateOperation, ctx: ValidateContext, partition: string) {
  if (
    ctx.partition !== partition ||
    op.op !== 'upsert' ||
    !op.row ||
    op.row.owner_id !== ctx.actorId ||
    op.stored
  )
    return;
  return op.row;
}
