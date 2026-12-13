// Before ledgerScale, the browser used ISO exponents for this set. Unversioned readers and
// writers remain compatible everywhere else. Never infer the unit from a stored amount.
const incompatible = new Set([
  "JPY", "KRW", "VND", "CLP", "ISK", "UGX", "RWF", "XAF", "XOF", "KMF", "DJF", "GNF", "PYG", "VUV",
  "BHD", "IQD", "JOD", "KWD", "LYD", "OMR", "TND",
]);

export function compatibleScale(body: object, currency: unknown): boolean {
  if ("ledgerScale" in body) return body.ledgerScale === 2;
  return typeof currency === "string" && !incompatible.has(currency.trim().toUpperCase());
}
