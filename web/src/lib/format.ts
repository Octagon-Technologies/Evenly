/**
 * Display helpers. Money arrives as integer subunits and stays that way — nothing here does
 * arithmetic, it only renders (see `money/` for the arithmetic, and never mix the two).
 *
 * The bill is shown in **its own currency**, never converted to the guest's locale currency
 * (spec §12.3). A guest converting in her head is a guest paying the wrong number.
 */

/** Hide trailing zeros for whole units only. An uneven split can leave fractional yen. */
const ZERO_DECIMAL = new Set(['JPY', 'KRW', 'VND', 'CLP', 'ISK', 'UGX', 'RWF', 'XAF', 'XOF', 'KMF', 'DJF', 'GNF', 'PYG', 'VUV']);
// Storage and payment entry match the mobile ledger for every currency.
export const LEDGER_SCALE = 2;

function displayDigits(subunits: number, currency: string): number {
  return subunits % 100 === 0 && ZERO_DECIMAL.has(currency?.toUpperCase()) ? 0 : LEDGER_SCALE;
}

/** `$34.20`. Falls back to the plain code when a runtime doesn't know the currency. */
export function money(subunits: number, currency: string): string {
  const digits = displayDigits(subunits, currency);
  const value = subunits / 100;
  try {
    // narrowSymbol: "$23.40" as the app prints it, not the "US$23.40" some locales give.
    return new Intl.NumberFormat(undefined, {
      style: 'currency',
      currency: currency || 'USD',
      currencyDisplay: 'narrowSymbol',
      minimumFractionDigits: digits,
      maximumFractionDigits: digits,
    }).format(value);
  } catch {
    return `${value.toFixed(digits)} ${currency ?? ''}`.trim();
  }
}

/** The currency's own symbol ("$", "KSh", "€"), for an amount field's prefix. */
export function symbol(currency: string): string {
  try {
    const parts = new Intl.NumberFormat(undefined, { style: 'currency', currency: currency || 'USD', currencyDisplay: 'narrowSymbol' }).formatToParts(0);
    return parts.find((p) => p.type === 'currency')?.value ?? currency;
  } catch {
    return currency;
  }
}

/** `34.20` — the amount column, where the currency symbol would just repeat down the page. */
export function amount(subunits: number, currency: string): string {
  const digits = displayDigits(subunits, currency);
  return (subunits / 100).toFixed(digits);
}

/** Parses "12.34", "$12.34", "12,34" into subunits. Returns null when there is no number in there. */
export function parseAmount(raw: string, _currency: string): number | null {
  const cleaned = raw.replace(/[^0-9.,-]/g, '').replace(/,/g, '.');
  const parts = /^(-?)([0-9]*)(?:[.]([0-9]{0,2}))?$/.exec(cleaned);
  if (!parts || (!parts[2] && !parts[3])) return null;
  const cents = Number(parts[2] + (parts[3] ?? '').padEnd(LEDGER_SCALE, '0'));
  if (!Number.isSafeInteger(cents)) return null;
  return parts[1] ? -cents : cents;
}

/** `28 Jul` — the evidence strip's date. Input is the DB's `expense_date`. */
export function shortDate(iso: string): string {
  const d = new Date(iso.length <= 10 ? `${iso}T00:00:00` : iso);
  if (Number.isNaN(d.getTime())) return iso;
  return new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'short' }).format(d);
}

/** Avatar initials, the app's `initialsOf`: first letter of up to two words ("Andrew Chelimo" → "AC"). */
export function initial(name: string): string {
  const parts = (name ?? '').trim().split(' ').filter(Boolean);
  if (parts.length === 0) return '?';
  return parts
    .slice(0, 2)
    .map((p) => ([...p][0] ?? '').toUpperCase())
    .join('');
}

/** How each payment app spells its own name — the DB stores a lowercase key, people read a brand. */
const PAYMENT_APPS: Record<string, string> = {
  venmo: 'Venmo',
  cashapp: 'Cash App',
  paypal: 'PayPal',
  zelle: 'Zelle',
};

export function paymentAppName(app: string | null): string {
  if (!app) return 'their app';
  return PAYMENT_APPS[app.toLowerCase()] ?? app;
}

/** A payment's stored method as the app's picker names it (`PAYMENT_METHODS`). An unknown one shows as written. */
const PAYMENT_METHODS: Record<string, string> = { VENMO: 'Venmo', CASH_APP: 'Cash App', PAYPAL: 'PayPal', ZELLE: 'Zelle', MPESA: 'M-Pesa', CASH: 'Cash', BANK: 'Bank transfer', OTHER: 'Other' };

export function paymentMethodName(app: string | null): string | null {
  return app ? (PAYMENT_METHODS[app] ?? app) : null;
}

/** The two store listings, named once so the claim footnote and the marketing site can't drift apart. */
export const APP_STORE_URL = 'https://apps.apple.com/app/evenly';
export const PLAY_STORE_URL = 'https://play.google.com/store/apps/details?id=app.splitevenly';

/** Pre-launch the waitlist *is* the landing page, so this is `/` and not `/waitlist`: both
 *  URLs render it, but only `/` is canonical and internal links should not point away from
 *  the URL being indexed. `/waitlist` stays routable for links already in the wild. */
export const WAITLIST_URL = '/';

/**
 * Neither store listing exists yet, so every "get the app" affordance would be a dead link. While
 * this is true they all resolve to the waitlist instead.
 *
 * **Flip this to `false` on the day both listings are live, and nothing else.** Every call site in
 * the bundle routes through the three helpers below precisely so the switch is one line rather than
 * a hunt through five components. The copy that changes with it (`Get early access` vs `Get the
 * app`) reads this same constant.
 */
export const PRE_LAUNCH = true;

/** Where the App Store badge points. */
export function appStoreLink(): string {
  return PRE_LAUNCH ? WAITLIST_URL : APP_STORE_URL;
}

/** Where the Google Play badge points. */
export function playStoreLink(): string {
  return PRE_LAUNCH ? WAITLIST_URL : PLAY_STORE_URL;
}

/** Routes the install footnote to the right store, by user agent (spec §2.8). */
export function storeUrl(): string {
  if (PRE_LAUNCH) return WAITLIST_URL;
  const ua = navigator.userAgent ?? '';
  if (/iPhone|iPad|iPod/i.test(ua)) return APP_STORE_URL;
  if (/Android/i.test(ua)) return PLAY_STORE_URL;
  return 'https://split-evenly.app';
}

/**
 * A person's name as shown: each word starts with a capital ("purity wanjiru" becomes "Purity Wanjiru"). Only
 * the first letter changes, so "McDonald" keeps its inner capital. Mirrors the app's `capitalizeName`
 * (domain/people/People.kt); display only, the name is stored as typed.
 */
export function capitalizeName(name: string): string {
  return name
    .split(' ')
    .map((w) => (w ? w[0].toLocaleUpperCase() + w.slice(1) : w))
    .join(' ');
}

/** Response keys that hold a person's name. `merchant_name` and `groupName` are deliberately not here. */
const PERSON_NAME_KEYS = new Set(['name', 'payerName', 'payerOutsideName', 'winnerName']);

/** Capitalizes every person's name in an API response, in place, so no screen can forget to. */
export function capitalizeNamesIn<T>(value: T): T {
  if (Array.isArray(value)) {
    for (const v of value) capitalizeNamesIn(v);
  } else if (value && typeof value === 'object') {
    const obj = value as Record<string, unknown>;
    for (const [k, v] of Object.entries(obj)) {
      if (PERSON_NAME_KEYS.has(k) && typeof v === 'string') obj[k] = capitalizeName(v);
      else if (v && typeof v === 'object') capitalizeNamesIn(v);
    }
  }
  return value;
}
