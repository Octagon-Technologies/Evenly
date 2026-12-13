/**
 * The link that opens the payer's payment app with the amount filled in. A port of the app's
 * `domain/settlement/DeepLinkBuilder.kt`; the templates and the handle escaping must match it.
 *
 * USD only, as in the app: Venmo and Cash App are US-only, and the PayPal template names USD. Zelle
 * has no link at all, so a Zelle payer gets copy-and-paste instead.
 */

export type LinkApp = 'venmo' | 'cashapp' | 'paypal';

/** The lower-cased app code from the API when it has a link, else null. */
export function linkApp(app: string | null | undefined): LinkApp | null {
  const a = app?.toLowerCase();
  return a === 'venmo' || a === 'cashapp' || a === 'paypal' ? a : null;
}

export function payLink(
  app: string | null | undefined,
  handle: string | null | undefined,
  amountSubunits: number,
  currency: string,
  note: string,
): string | null {
  const which = linkApp(app);
  if (!which || !handle || currency.toUpperCase() !== 'USD' || amountSubunits <= 0) return null;
  const dollars = `${Math.floor(amountSubunits / 100)}.${String(amountSubunits % 100).padStart(2, '0')}`;
  const safe = escapeHandle(handle);
  switch (which) {
    case 'venmo':
      return `venmo://paycharge?txn=pay&recipients=${safe}&amount=${dollars}&note=${encodeURIComponent(note)}`;
    case 'cashapp':
      return `https://cash.app/${safe}/${dollars}`;
    case 'paypal':
      return `https://paypal.me/${safe}/${dollars}USD`;
  }
}

/**
 * Escapes only what could change the URL's shape (`DeepLinkBuilder.escapeHandle`): a handle like
 * `bob&amount=99` must not add a second amount. `@`, `$`, `.` and the like pass through untouched.
 */
function escapeHandle(handle: string): string {
  let out = '';
  for (const ch of handle) {
    const code = ch.charCodeAt(0);
    if ('%&=?#/\\'.includes(ch) || code <= 0x20 || code === 0x7f) {
      out += '%' + code.toString(16).toUpperCase().padStart(2, '0');
    } else {
      out += ch;
    }
  }
  return out;
}
