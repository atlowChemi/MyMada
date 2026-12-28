export const leaseTime = 60_000;
export const queueRetries = 3;
export const backoff = (attempt: number) =>
  Math.min(60 * 60_000, 60_000 * 2 ** Math.min(attempt, 6));
