export function reference(value: unknown): string {
  if (typeof value !== 'string' || !value.trim() || value.length > 128)
    throw new Error('Invalid reference');
  return value;
}
