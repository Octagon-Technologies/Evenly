/**
 * The phone's Back button for in-page layers (sheets, pushed screens, the image viewer, a tab), so the
 * web steps back the way the app does and only leaves the site from the first screen.
 *
 * Each open layer owns one history entry. Back pops the entry and closes the topmost layer. A layer the
 * page closes itself (Done, the scrim, a save) gives its entry back with `history.go(-n)`, whose
 * `popstate` is swallowed. That give-back waits a microtask: when one layer closes and another opens in
 * the same tick (a sheet that hands off to a screen), the new layer reuses the entry with
 * `replaceState` instead, because a `pushState` racing a pending `history.go` would traverse from the
 * wrong entry.
 *
 * A reload (or a return to the page the browser did not keep in memory) leaves the previous load's
 * entries in history with no layer behind them. Each entry is tagged with the load that made it, and Back
 * that lands on another load's entry with no live layer left steps on past it, so no press is spent doing
 * nothing. Back before the guest has touched the page may still leave the site: browsers skip entries a page
 * added without any user interaction, a rule against back-button traps that no page can opt out of.
 */

interface Layer {
  close: () => void;
}

const stack: Layer[] = [];
let orphaned = 0;
let swallow = 0;
let listening = false;
/** Tags this load's entries, so a reload can tell its own from the ones an earlier load left behind. */
const LOAD = Math.random().toString(36).slice(2);

function isLeftover(state: unknown): boolean {
  const s = state as { evLayer?: number; evLoad?: string } | null;
  return Boolean(s && typeof s.evLayer === 'number' && s.evLoad !== LOAD);
}

/** The entry the page is on, so a Back press knows whether it started on an earlier load's entry. */
let here: unknown = typeof window === 'undefined' ? null : history.state;
/** Set while Back is stepping on by itself: past leftovers only, or (after a press that closed nothing)
 *  past every entry of this page, which all show the screen already on it. */
let chain: 'leftovers' | 'all' | null = null;

/** The page's address since an in-place navigation, null before one. Entries made earlier still carry the old one. */
let pageUrl: string | null = null;

/** Gives the page a new address without a reload. Entries it already owns are corrected as Back reaches them, so
 *  reloading on any of them opens the page that is on screen. */
export function replaceUrl(path: string): void {
  pageUrl = path;
  fixUrl();
}

function fixUrl() {
  if (pageUrl === null || isLeftover(history.state) || location.pathname === pageUrl) return;
  history.replaceState(history.state, '', pageUrl);
}

function onPop() {
  const started = here;
  here = history.state;
  fixUrl();
  if (swallow > 0) {
    swallow--;
    return;
  }
  // A forward entry belongs to a layer that has already been closed. Returning to that
  // entry must never pop a live layer or release the identity beneath it.
  const depth = (state: unknown) => {
    const entry = state as { evLoad?: string; evLayer?: number } | null;
    return entry?.evLoad === LOAD ? (entry.evLayer ?? 0) : 0;
  };
  if (depth(here) > depth(started)) {
    swallow++;
    history.back();
    return;
  }
  let mode = chain;
  chain = null;
  if (!mode) {
    const closed = stack.pop();
    closed?.close();
    // A press that closed a layer stops at the first entry of this load (the screen it went back to). One
    // that started on a leftover closed nothing and changed nothing, so it carries on off this page.
    mode = closed ? 'leftovers' : isLeftover(started) ? 'all' : null;
  }
  if (!mode) return;
  const keepGoing = mode;
  // Waits a microtask so a give-back the close just queued traverses first.
  queueMicrotask(() => {
    if (stack.length > 0 || orphaned > 0 || swallow > 0) return;
    if (isLeftover(history.state) || (keepGoing === 'all' && history.state === null)) {
      chain = keepGoing;
      history.back();
    }
  });
}

function listen() {
  if (listening || typeof window === 'undefined') return;
  window.addEventListener('popstate', onPop);
  listening = true;
}
// From the first import, not the first layer: a page that reloads onto a root screen opens no layer, yet its
// leftover entries still need stepping past.
listen();

function flush() {
  if (orphaned === 0) return;
  swallow += 1;
  history.go(-orphaned);
  orphaned = 0;
}

/**
 * Registers an open layer and returns its release, to call when the layer closes for any reason. Call
 * it from an `$effect` that runs while the layer is open and return the release as the cleanup.
 */
export function openBackLayer(close: () => void): () => void {
  if (typeof window === 'undefined') return () => {};
  listen();
  const layer: Layer = { close };
  stack.push(layer);
  if (orphaned > 0) {
    orphaned--;
    history.replaceState({ evLayer: stack.length, evLoad: LOAD }, '');
    here = history.state;
  } else {
    history.pushState({ evLayer: stack.length, evLoad: LOAD }, '');
    here = history.state;
  }
  return () => {
    const i = stack.indexOf(layer);
    // Already gone: Back closed it and its entry is spent.
    if (i === -1) return;
    stack.splice(i, 1);
    orphaned++;
    queueMicrotask(flush);
  };
}
