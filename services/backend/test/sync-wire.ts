import assert from 'node:assert/strict';
import type { Miniflare } from 'miniflare';
import {
  decodeMessage,
  decodeRowsSegment,
  encodeMessage,
  PROTOCOL_WIRE_VERSION,
  registrationDigest,
  unitId,
  type RequestFrame,
} from '@syncular/core';

export async function syncFrames(
  mf: Miniflare,
  url: string,
  {
    bearer,
    clientId,
    schemaVersion,
    logEpoch,
    frames,
  }: {
    bearer: string;
    clientId: string;
    schemaVersion: number;
    logEpoch: string;
    frames: RequestFrame[];
  },
) {
  const response = await mf.dispatchFetch(url, {
    method: 'POST',
    headers: {
      authorization: `Bearer ${bearer}`,
      'content-type': 'application/vnd.syncular.sync.v2',
    },
    body: encodeMessage({
      wireVersion: PROTOCOL_WIRE_VERSION,
      msgKind: 'request',
      frames: [{ type: 'REQ_HEADER', clientId, schemaVersion, logEpoch }, ...frames],
    }),
  });
  assert.equal(response.status, 200, await response.clone().text());
  return decodeMessage(new Uint8Array(await response.arrayBuffer())).frames;
}

export function pullFrames({
  scopes,
  cursor,
  maxSnapshotPages,
}: {
  scopes: Record<string, string>;
  cursor: number;
  maxSnapshotPages: number;
}): RequestFrame[] {
  return [
    {
      type: 'PULL_HEADER',
      limitCommits: 100,
      limitSnapshotRows: 100,
      maxSnapshotPages,
      accept: 1,
      cursor,
      registrationDigest: registrationDigest([scopes]),
      echoDigest: new Uint8Array(),
    },
    { type: 'UNIT', scopes },
    { type: 'PROGRESS', id: unitId(scopes), cursor },
  ];
}

export function inlineRows(frames: ReturnType<typeof decodeMessage>['frames']) {
  return frames.flatMap((frame) =>
    frame.type === 'SEGMENT_INLINE' ? decodeRowsSegment(frame.payload).blocks.flat() : [],
  );
}
