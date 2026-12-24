<script lang="ts">
  import { isVideo, isVisual } from "../lib/media";
  import { canOpen, copy, copyImage, open, save } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { remove } from "../lib/sync";
  import type { FileInfo, Message } from "../lib/types";
  import { ui } from "../lib/ui.svelte";
  import Icon, { type IconName } from "./Icon.svelte";

  let { message, file, x, y }: { message: Message; file?: FileInfo; x: number; y: number } = $props();

  const items = $derived.by(() => {
    // Constants, because the actions run after the menu has closed and its props are gone.
    const m = message;
    const target = file ?? (m.files.length === 1 ? m.files[0] : undefined);
    const sent = !store.pending(m.id);
    const link = /https?:\/\/[^\s<>"]+/.exec(m.body)?.[0];
    const list: [IconName, string, () => unknown, boolean?][] = [];
    if (m.body) list.push(["copy", link === m.body ? "Copy link" : "Copy text", async () => (await copy(m.body), ui.say("Copied"))]);
    if (link && link !== m.body) list.push(["copy", "Copy link", async () => (await copy(link), ui.say("Copied"))]);
    if (sent && target) {
      if (isVisual(target) && !isVideo(target) && navigator.clipboard && "ClipboardItem" in window)
        list.push(["copy", "Copy image", () => copyImage(target).then(() => ui.say("Copied"), () => ui.say("This image can't be copied. Save it instead."))]);
      if (canOpen(target) && !isVisual(target)) list.push(["file", "Open", () => open(target)]);
      list.push(["download", "Save file", () => save(target)]);
    }
    if (sent && m.files.length > 1) list.push(["download", `Save all ${m.files.length} files`, async () => {
      for (const f of m.files) (await save(f), await new Promise((r) => setTimeout(r, 300))); // browsers drop downloads started together
    }]);
    if (m.body || m.files.length) list.push(["edit", m.body ? "Edit" : "Add a caption", () => (ui.editing = m)]);
    list.push(["select", "Select", () => ui.toggle(m.id)]);
    list.push(["trash", "Delete", async () => (await ui.ask("Delete this message on all your devices?", "Delete")) && remove(m.id), true]);
    return list;
  });

  const close = () => (ui.menu = null);

  /** Opens next to the pointer, moved as needed to stay on the screen. */
  function place(el: HTMLElement) {
    const { width, height } = el.getBoundingClientRect();
    el.style.left = `${Math.max(8, Math.min(x, innerWidth - width - 8))}px`;
    el.style.top = `${Math.max(8, y + height > innerHeight - 8 ? y - height : y)}px`;
    const before = document.activeElement as HTMLElement | null;
    el.querySelector("button")!.focus({ focusVisible: false } as FocusOptions);
    return () => before?.isConnected && before.focus();
  }

  function onkeydown(e: KeyboardEvent) {
    if (e.key === "Escape" || e.key === "Tab") return (e.preventDefault(), e.stopPropagation(), close());
    const step = { ArrowDown: 1, ArrowUp: -1 }[e.key];
    if (!step) return;
    e.preventDefault();
    const all = [...(e.currentTarget as HTMLElement).querySelectorAll("button")];
    all.at((all.indexOf(document.activeElement as HTMLButtonElement) + step) % all.length)!.focus();
  }
</script>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="backdrop" onpointerdown={(e) => e.target === e.currentTarget && (e.preventDefault(), close())} oncontextmenu={(e) => (e.preventDefault(), close())}>
  <div class="menu" role="menu" tabindex="-1" {onkeydown} {@attach place}>
    {#each items as [icon, text, run, danger]}
      <button role="menuitem" class={{ danger }} onclick={() => (close(), run())}><Icon name={icon} size={20} />{text}</button>
    {/each}
  </div>
</div>

<style>
  .backdrop { position: fixed; inset: 0; z-index: 10; }
  .menu { position: absolute; min-width: 190px; padding: 6px; border-radius: 12px; background: var(--bar); box-shadow: 0 4px 24px rgb(0 0 0 / 0.28); }
  button { width: 100%; min-height: 40px; display: flex; align-items: center; gap: 12px; padding: 0 12px; border-radius: 8px; text-align: left; font-size: 15px; }
  button:hover, button:focus-visible { background: var(--field); outline: none; }
  .danger { color: var(--danger); }
  @media (pointer: coarse) { button { min-height: 46px; font-size: 16px; } }
</style>
