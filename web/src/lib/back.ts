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
 */

interface Layer {
  close: () => void;
}

const stack: Layer[] = [];
let orphaned = 0;
let swallow = 0;
let listening = false;

function onPop() {
  if (swallow > 0) {
    swallow--;
    return;
  }
  // An entry left over from before a reload has no layer behind it: stepping past it is all Back does.
  stack.pop()?.close();
}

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
  if (!listening) {
    window.addEventListener('popstate', onPop);
    listening = true;
  }
  const layer: Layer = { close };
  stack.push(layer);
  if (orphaned > 0) {
    orphaned--;
    history.replaceState({ evLayer: stack.length }, '');
  } else {
    history.pushState({ evLayer: stack.length }, '');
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
