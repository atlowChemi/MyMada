// Preserve local-part spelling, including case, dots and plus tags; only DNS domains are case-insensitive.
export function normalizedEmail(email: string) {
  if (
    email.length > 254 ||
    !/^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\.[A-Za-z]{2,}$/.test(
      email,
    )
  )
    return null;
  const at = email.lastIndexOf('@');
  const local = email.slice(0, at);
  if (
    local.length > 64 ||
    local.startsWith('.') ||
    local.endsWith('.') ||
    local.includes('..') ||
    email
      .slice(at + 1)
      .split('.')
      .some((label) => label.length > 63 || label.startsWith('-') || label.endsWith('-'))
  )
    return null;
  return local + '@' + email.slice(at + 1).toLowerCase();
}
