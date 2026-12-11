<script lang="ts">
  /**
   * `EvAvatar` (ui/components/EvAvatar.kt): Xs 22 by default, `sm` 28, `md` 36, `lg` 56; `me` is solid blue.
   * `tint` colours it by name, for the "Who are you?" picker only, where grey initials made every tile look alike.
   */
  import { initial } from '../lib/format.ts';

  interface Props {
    name: string;
    me?: boolean;
    tint?: boolean;
    size?: 'xs' | 'sm' | 'md' | 'lg';
  }

  const { name, me = false, tint = false, size = 'xs' }: Props = $props();

  const TINTS = ['#e8774a', '#2f9e8f', '#7c5cd6', '#d0567f', '#3b82c4', '#c99a2e', '#4f9d4a'];
  // A stable hash, so a name keeps its colour across visits and screens.
  const colour = $derived(TINTS[[...name.toLowerCase()].reduce((a, c) => (a * 31 + c.charCodeAt(0)) >>> 0, 7) % TINTS.length]);
</script>

<span
  class="av"
  class:av--me={me}
  class:av--sm={size === 'sm'}
  class:av--md={size === 'md'}
  class:av--lg={size === 'lg'}
  style={tint && !me ? `background:${colour};border-color:${colour};color:#fff` : undefined}
  aria-hidden="true">{initial(name)}</span
>
