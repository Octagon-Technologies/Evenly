/**
 * Watches for other people's changes on a bill or group page.
 *
 * The app hears about changes from the `group_activity` doorbell over realtime; a guest cannot (its RLS
 * is membership-scoped and the page ships no Supabase client), so the page asks `version` for the same
 * doorbell row every few seconds and re-reads the whole bill or group only when it moved. A quiet table
 * costs one tiny read per check, and a change shows in about `CHECK_MS`. A full read every `FULL_MS`
 * catches what never rings the doorbell (a renamed person, a revoked link).
 */
import { api } from './api.ts';

export const CHECK_MS = 3_000;
export const FULL_MS = 30_000;

export function watchChanges(opts: {
  token: () => string;
  /** The version the page last read; undefined means it has none yet, so read in full. */
  known: () => number | undefined;
  reload: () => Promise<unknown>;
  /** True while the page should not re-read (a write in flight, a dead link). */
  paused?: () => boolean;
}): () => void {
  let lastFull = Date.now();
  let checking = false;

  const full = async () => {
    lastFull = Date.now();
    await opts.reload();
  };

  const tick = async () => {
    if (document.visibilityState !== 'visible' || checking || opts.paused?.()) return;
    checking = true;
    try {
      const known = opts.known();
      if (known === undefined || Date.now() - lastFull >= FULL_MS) return void (await full());
      const { version } = await api.version(opts.token());
      if (version !== known) await full();
    } catch {
      // The full read is what reports a dead link or a lost connection to the guest.
      await full();
    } finally {
      checking = false;
    }
  };

  const onShow = () => {
    if (document.visibilityState === 'visible' && !opts.paused?.()) void full();
  };

  const timer = setInterval(() => void tick(), CHECK_MS);
  document.addEventListener('visibilitychange', onShow);
  window.addEventListener('focus', onShow);
  return () => {
    clearInterval(timer);
    document.removeEventListener('visibilitychange', onShow);
    window.removeEventListener('focus', onShow);
  };
}
