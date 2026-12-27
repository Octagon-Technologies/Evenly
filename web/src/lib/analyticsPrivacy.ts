// What PostHog is allowed to see on the website. Bill and invite links are live credentials: whoever holds
// one can open the bill, so the secret part must never leave in a URL, an attribute or a recording.

const SECRET_PATH = /(\/{1,2}[bjsg]\/)[^/?#\s"'<>&]+/gi;
const SECRET_QUERY = /([?&](?:b|token|code|access_token|refresh_token)=)[^&#\s"'<>]+/gi;

export function hideLinkSecrets(text: string): string {
  return text.replace(SECRET_PATH, '$1hidden').replace(SECRET_QUERY, '$1hidden');
}

/** [value] with every string inside it cleaned. */
export function cleanDeep<T>(value: T): T {
  if (typeof value === 'string') return hideLinkSecrets(value) as T;
  if (Array.isArray(value)) return value.map(cleanDeep) as T;
  if (value && Object.getPrototypeOf(value) === Object.prototype) {
    return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, cleanDeep(v)])) as T;
  }
  return value;
}

/** Attributes that carry words. PostHog's text masking skips them, and screen-reader labels name people and dishes. */
const WORDED = /^(aria-(label|description|valuetext|roledescription|placeholder)|title|alt|placeholder|value|content)$/;

/** A recording chunk with links cleaned and worded attributes removed. */
export function cleanRecording<T>(value: T): T {
  if (typeof value === 'string') return hideLinkSecrets(value) as T;
  if (Array.isArray(value)) return value.map(cleanRecording) as T;
  if (!value || typeof value !== 'object') return value;
  return Object.fromEntries(
    Object.entries(value).map(([k, v]) => [
      k,
      k === 'attributes' && v && !Array.isArray(v)
        ? cleanRecording(Object.fromEntries(Object.entries(v).filter(([name]) => !WORDED.test(name))))
        : cleanRecording(v),
    ]),
  ) as T;
}

/** Recordings keep layout and taps; all text, photos and private links are left out. */
export const privacyOptions = {
  person_profiles: 'identified_only',
  mask_all_text: true,
  mask_all_element_attributes: true,
  enable_recording_console_log: false,
  capture_performance: false,
  before_send: <E extends { event: string } | null>(e: E): E => (e && (e.event === '$snapshot' ? cleanRecording(e) : cleanDeep(e))) as E,
  session_recording: {
    maskAllInputs: true,
    // Compressed chunks reach `before_send` as opaque strings, which would skip `cleanRecording`.
    compress_events: false,
    maskTextSelector: '*',
    blockSelector: 'img, svg, canvas, [href*="/b/"], [href*="/j/"], [href*="/s/"], [href*="/g/"]',
    recordHeaders: false,
    recordBody: false,
    // PostHog also runs the page address of a recording through this.
    maskCapturedNetworkRequestFn: <R extends { name?: string }>(r: R): R => ({ ...r, name: r.name && hideLinkSecrets(r.name) }),
  },
};
