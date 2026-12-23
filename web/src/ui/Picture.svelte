<script lang="ts">
  import { onMount } from "svelte";
  import { fileUrl, thumbUrl } from "../lib/api";
  import { blur, formatDuration, isVideo } from "../lib/media";
  import { store } from "../lib/store.svelte";
  import { localFile } from "../lib/sync";
  import type { FileInfo } from "../lib/types";
  import Icon from "./Icon.svelte";

  let { file: f, crop, wide, onopen }: { file: FileInfo; crop: boolean; wide: boolean; onopen: () => void } = $props();

  const part = $derived(store.progress[f.id]);
  const ratio = $derived(Math.min(2.4, Math.max(0.6, f.width! / f.height!)));
  const width = $derived(Math.min(420, 460 * ratio, Math.max(220, f.width!)));

  // While it is being sent, the picture comes from this device. It stays the source afterwards, so nothing flickers.
  let local = $state<string | null | undefined>(
    store.outbox.some((o) => o.files.some((x) => x.id === f.id)) ? undefined : null,
  );
  onMount(() => {
    let url = "";
    let gone = false;
    if (local === undefined)
      void Promise.resolve(localFile(f.id)).then((u) => {
        const blob = u && (u.thumb ?? (isVideo(f) ? null : u.file));
        if (!gone) local = blob ? (url = URL.createObjectURL(blob)) : null;
      });
    return () => ((gone = true), URL.revokeObjectURL(url));
  });
  const src = $derived(local === undefined ? "" : (local ?? (f.has_thumb ? thumbUrl(f.id) : isVideo(f) ? "" : fileUrl(f))));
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
