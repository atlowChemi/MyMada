// Stable keys for installed merhav indices 0–11; JSON property order is irrelevant.
export const dispatchRegions = [
  'jerusalem',
  'ayalon',
  'asher',
  'gilboa',
  'dan',
  'yarden',
  'yarkon',
  'carmel',
  'lachish',
  'negev',
  'sharon',
  'moked4',
] as const;

export function validateDispatchConfig(content: string) {
  if (new TextEncoder().encode(content).length > 8192)
    throw new Error('Invalid dispatch configuration');
  const value: unknown = JSON.parse(content);
  if (!value || typeof value !== 'object' || Array.isArray(value))
    throw new Error('Invalid dispatch configuration');
  const config = value as Record<string, unknown>;
  if (
    Object.keys(config).some((key) => key !== 'version' && key !== 'phones') ||
    config.version !== 1 ||
    !config.phones ||
    typeof config.phones !== 'object' ||
    Array.isArray(config.phones)
  )
    throw new Error('Invalid dispatch configuration');
  const phones = config.phones as Record<string, unknown>;
  if (
    Object.keys(phones).length !== dispatchRegions.length ||
    dispatchRegions.some(
      (region) => typeof phones[region] !== 'string' || !/^\+[1-9]\d{7,14}$/.test(phones[region]),
    )
  )
    throw new Error('Invalid dispatch configuration');
}
