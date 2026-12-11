<script lang="ts">
  /** The app icon's feather in `currentColor`. */
  import { FEATHER_PATH } from '../lib/feather.ts';
  const { size = 16 }: { size?: number } = $props();
</script>

<svg width={size} height={size} viewBox="0 0 100 100" fill="currentColor" aria-hidden="true">
  <path d={FEATHER_PATH} />
</svg>
