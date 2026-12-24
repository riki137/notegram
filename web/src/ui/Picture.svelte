<script lang="ts">
  import { onMount } from "svelte";
  import { blur, formatDuration, isVideo, loadFile, loadThumb } from "../lib/media";
  import { store } from "../lib/store.svelte";
  import { localFile } from "../lib/sync";
  import type { FileInfo } from "../lib/types";
  import Icon from "./Icon.svelte";

  let { file: f, crop, wide, onopen }: { file: FileInfo; crop: boolean; wide: boolean; onopen: () => void } = $props();

  const part = $derived(store.progress[f.id]);
  const ratio = $derived(Math.min(2.4, Math.max(0.6, f.width! / f.height!)));
  const width = $derived(Math.min(420, 460 * ratio, Math.max(220, f.width!)));

  // While it is being sent, the picture comes from this device. It stays the source afterwards, so nothing flickers.
  let src = $state("");
  const picture = async () => {
    const sending = store.outbox.some((o) => o.files.some((x) => x.id === f.id));
    const local = sending ? await localFile(f.id) : undefined;
    if (local) return local.thumb ?? (isVideo(f) ? null : local.file);
    return f.has_thumb ? loadThumb(f) : isVideo(f) ? null : loadFile(f);
  };
  onMount(() => {
    let gone = false;
    picture().then((blob) => blob && !gone && (src = URL.createObjectURL(blob)), () => {}); // offline: the blurred preview stays
    return () => ((gone = true), URL.revokeObjectURL(src));
  });
</script>

<button
  class={{ crop, wide }}
  data-file={f.id}
  aria-label="Open {f.name}"
  onclick={onopen}
  style:width={crop ? undefined : `${width}px`}
  style:aspect-ratio={crop ? (wide ? 2 : 1) : ratio}
  style:background-image={f.thumbhash ? `url(${blur(f.thumbhash)})` : undefined}
>
  {#if src}<img {src} alt={f.name} decoding="async" draggable="false" />{/if}
  {#if part !== undefined}
    <span class="center" style:--part={part}><span class="ring"></span></span>
  {:else if isVideo(f)}
    <span class="center"><Icon name="play" size={26} /></span>
  {/if}
  {#if f.duration}<span class="duration">{formatDuration(f.duration)}</span>{/if}
</button>

<style>
  button { position: relative; display: block; min-width: 100%; max-width: 100%; overflow: hidden; background: var(--field) center/cover; }
  .wide { grid-column: span 2; }
  img { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; }
  .center { position: absolute; inset: 0; margin: auto; width: 50px; height: 50px; display: grid; place-items: center; border-radius: 50%; background: rgb(28 35 38 / 0.62); color: #fff; }
  .ring { width: 38px; height: 38px; border-radius: 50%; background: conic-gradient(#fff calc(var(--part) * 360deg), rgb(255 255 255 / 0.25) 0); mask: radial-gradient(circle, transparent 15px, #000 16px); }
  .duration { position: absolute; left: 8px; top: 8px; padding: 1px 7px; border-radius: 10px; background: rgb(28 35 38 / 0.62); color: #fff; font-size: 12px; }
</style>
