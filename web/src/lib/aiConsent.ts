// Whether this browser may send receipts to Claude AI. Only a yes is remembered: here a scan does nothing but
// fill in the form, so after a no there is no photo to keep, and tapping Camera again should ask again.

const KEY = 'evenly.web.ai_receipts';
let allowed: boolean | null = null;

export function aiReceiptsAllowed(): boolean {
  if (allowed === null) {
    try {
      allowed = window.localStorage.getItem(KEY) === '1';
    } catch {
      allowed = false;
    }
  }
  return allowed;
}

export function setAiReceiptsAllowed(yes: boolean): void {
  allowed = yes;
  try {
    if (yes) window.localStorage.setItem(KEY, '1');
    else window.localStorage.removeItem(KEY);
  } catch {
    // No storage (private browsing): the answer lasts until the page closes.
  }
}
