<script lang="ts">
  import { renderSVG } from "uqr";
  import { untrack } from "svelte";
  import { api, ApiError, server, setServer } from "../lib/api";
  import { isTouch } from "../lib/platform";
  import { store } from "../lib/store.svelte";
  import { stop } from "../lib/sync";
  import { ui } from "../lib/ui.svelte";
  import Icon from "./Icon.svelte";

  let { signedOut }: { signedOut: () => void } = $props();

  interface Session { id: number; device: string; last_seen: number; current: boolean }
  interface User { id: number; name: string; is_admin: boolean }
  const titles = { "": "Settings", devices: "Devices", people: "People", person: "Add person", password: "Change password" };
  type Page = keyof typeof titles;

  let dialog: HTMLDialogElement;
  let page = $state<Page>("");
  let sessions = $state.raw<Session[] | null>(null);
  let users = $state.raw<User[] | null>(null);
  let qr = $state("");
  let busy = $state(false);
  let failed = $state("");
  let old = $state("");
  let fresh = $state("");
  let name = $state("");
  let shown = $state(false);

  const origin = server.url || location.origin;
  const at = new URL(origin);
  const local = /^(localhost|127\..*|\[::1\]|0\.0\.0\.0)$/.test(at.hostname);

  async function attempt(f: () => Promise<unknown>) {
    const from = page;
    failed = "";
    try {
      await f();
    } catch (e) {
      if (page === from) failed = e instanceof ApiError ? e.message : "The server can't be reached.";
    }
  }
  async function run(f: () => Promise<unknown>) {
    if (busy) return;
    busy = true;
    await attempt(f);
    busy = false;
  }
  async function load() {
    if (page === "devices") sessions = (await api<Session[]>("GET", "/api/sessions")).sort((a, b) => +b.current - +a.current);
    if (page === "people") users = await api("GET", "/api/users");
  }
  function go(to: Page) {
    dialog.focus(); // the button that was pressed is about to disappear
    page = to;
    qr = old = fresh = name = "";
    shown = false;
    void attempt(load);
  }

  const pair = () =>
    run(async () => {
      const { code } = await api("POST", "/api/pair");
      // Generated here from our own address and a hex code, so it is safe to insert as markup.
      qr = renderSVG(`${origin}/pair#${code}`, { border: 2 });
    });
  // The code disappears when it expires, or as soon as the other device has used it.
  $effect(() => {
    if (!qr) return;
    const before = untrack(() => sessions)?.map((s) => s.id);
    const expiry = setTimeout(() => (qr = ""), 300_000);
    const check = setInterval(async () => {
      await load().catch(() => {});
      const added = before && qr && sessions?.find((s) => !before.includes(s.id));
      if (!added) return;
      qr = "";
      ui.say(`${added.device || "The other device"} is signed in`);
    }, 2000);
    return () => (clearTimeout(expiry), clearInterval(check));
  });

  const submit = (f: () => Promise<unknown>) => (e: SubmitEvent) => (e.preventDefault(), run(f));
  const changePassword = submit(async () => {
    await api("POST", "/api/password", { old, new: fresh });
    go("");
    ui.say("Password changed. Other devices were signed out.");
  });
  const addUser = submit(async () => {
    const added = name.trim();
    await api("POST", "/api/users", { name: added, password: fresh });
    go("people");
    ui.say(`Added ${added}`);
  });

  async function signOutDevice(s: Session) {
    if (!(await ui.ask(`Sign out ${s.device || "this unknown device"}?`, "Sign out"))) return;
    await run(async () => (await api("DELETE", `/api/sessions/${s.id}`), await load()));
  }
  async function removeUser(u: User) {
    if (!(await ui.ask(`Remove ${u.name} and delete all their notes and files?`, "Remove"))) return;
    await run(async () => (await api("DELETE", `/api/users/${u.id}`), await load()));
  }

  async function signOut() {
    if (store.outbox.length && !(await ui.ask("Some messages haven't been saved to the server yet and will be lost. Sign out anyway?", "Sign out"))) return;
    busy = true;
    await api("POST", "/api/logout").catch(() => {});
    setServer({ url: server.url, token: "", media_key: "" });
    localStorage.removeItem("draft");
    ui.settings = false;
    await stop();
    signedOut();
  }

  function open(d: HTMLDialogElement) {
    dialog = d;
    d.showModal();
    d.focus(); // and not the close button, which would open with a ring around it
  }
  const focus = (el: HTMLElement) => el.focus();
  const reveal = (el: HTMLElement) => el.scrollIntoView({ block: "nearest" });

  const relative = new Intl.RelativeTimeFormat("en", { numeric: "auto" });
  function seen(t: number) {
    const minutes = Math.floor((Date.now() - t) / 60_000);
    if (minutes < 1) return "just now";
    if (minutes < 60) return relative.format(-minutes, "minute");
    if (minutes < 24 * 60) return relative.format(-Math.floor(minutes / 60), "hour");
    if (minutes < 7 * 24 * 60) return relative.format(-Math.floor(minutes / 60 / 24), "day");
    return new Date(t).toLocaleDateString([], { dateStyle: "medium" });
  }
</script>

{#snippet row(to: Page, detail: string)}
  <button class="row" onclick={() => go(to)}><span>{titles[to]}<small>{detail}</small></span><Icon name="next" size={20} /></button>
{/snippet}

{#snippet problem()}
  {#if failed}<p class="danger" role="alert" {@attach reveal}>{failed}</p>{/if}
{/snippet}

{#snippet waiting()}
  {#if failed}<button class="secondary" onclick={() => attempt(load)}>Try again</button>{:else}<p>Loading…</p>{/if}
{/snippet}

{#snippet newPassword(label: string)}
  <label>{label}, at least 8 characters <input class="field" type={shown ? "text" : "password"} bind:value={fresh} autocomplete="new-password" autocapitalize="off" spellcheck="false" minlength="8" required /></label>
  <label class="check"><input type="checkbox" bind:checked={shown} />Show password</label>
{/snippet}

<dialog aria-labelledby="settings-title" tabindex="-1" {@attach open} onclose={() => (ui.settings = false)} onpointerdown={(e) => e.target === dialog && dialog.close()}>
  <header>
    {#if page}<button class="icon-button" aria-label="Back" onclick={() => go(page === "person" ? "people" : "")}><Icon name="back" /></button>{/if}
    <h1 id="settings-title">{titles[page]}</h1>
    <button class="icon-button" aria-label="Close" onclick={() => dialog.close()}><Icon name="close" /></button>
  </header>
  <div class="page">
    {#if page === "devices"}
      <section>
        <h2>{isTouch ? "Add another device" : "Add your phone"}</h2>
        {#if local}
          <p>You are using Notegram at <span class="address">{at.host}</span>, which only works on this computer. Open it at an address your phone can reach, and the code to scan will be here. For example:</p>
          <dl>
            <dt>On your Wi-Fi, with this computer's IP address</dt>
            <dd>http://192.168.1.20{at.port && `:${at.port}`}</dd>
            <dt>From anywhere, with your own domain</dt>
            <dd>https://notes.example.com</dd>
          </dl>
        {:else if qr}
          <div class="qr" role="img" aria-label="Code to scan with another device">{@html qr}</div>
          <p>Scan it with the {isTouch ? "other device's" : "phone's"} camera. The code works once, for 5 minutes.</p>
        {:else}
          <p>Sign in on another device by scanning a code instead of typing the address and password.</p>
          <button class="primary" onclick={pair} disabled={busy}>Show code</button>
        {/if}
        {@render problem()}
      </section>
      <section>
        <h2>Signed in</h2>
        {#if sessions}
          <ul>
            {#each sessions as s (s.id)}
              <li><span>{s.device || "Unknown device"}<small>{s.current ? "This device" : `Last used ${seen(s.last_seen)}`}</small></span>
                {#if !s.current}<button class="secondary" aria-label="Sign out {s.device || 'unknown device'}" onclick={() => signOutDevice(s)} disabled={busy}>Sign out</button>{/if}</li>
            {/each}
          </ul>
        {:else}
          {@render waiting()}
        {/if}
      </section>
    {:else if page === "people"}
      <section>
        <p>Everyone has their own private notes.</p>
        {@render problem()}
        {#if users}
          <ul>
            {#each users as u (u.id)}
              <li><span>{u.name}{#if u.is_admin}<small>Admin</small>{/if}</span>
                {#if u.id !== store.me?.id}<button class="secondary" aria-label="Remove {u.name}" onclick={() => removeUser(u)} disabled={busy}>Remove</button>{/if}</li>
            {/each}
          </ul>
          <button class="primary" onclick={() => go("person")}>Add person</button>
        {:else}
          {@render waiting()}
        {/if}
      </section>
    {:else if page === "person"}
      <form onsubmit={addUser}>
        <p>They sign in at <span class="address">{at.host}</span> with this name and password.</p>
        <label>Name <input class="field" bind:value={name} autocomplete="off" autocapitalize="off" spellcheck="false" maxlength="64" required {@attach focus} /></label>
        {@render newPassword("Password")}
        <button class="primary" disabled={busy}>Add person</button>
        {@render problem()}
      </form>
    {:else if page === "password"}
      <form onsubmit={changePassword}>
        <input type="text" value={store.me?.name} autocomplete="username" hidden />
        <label>Current password <input class="field" type="password" bind:value={old} autocomplete="current-password" required {@attach focus} /></label>
        {@render newPassword("New password")}
        <p>Your other devices will be signed out.</p>
        <button class="primary" disabled={busy}>Change password</button>
        {@render problem()}
      </form>
    {:else}
      <p class="me">Signed in to <span class="address">{at.host}</span> as <span class="address">{store.me?.name}</span></p>
      <nav>
        {@render row("devices", isTouch ? "Add another device, or sign one out" : "Add your phone, or sign out a device")}
        {#if store.me?.is_admin}{@render row("people", "Who can use this server")}{/if}
        {@render row("password", "Signs out your other devices")}
        <button class="row danger" onclick={signOut} disabled={busy}>Sign out</button>
      </nav>
    {/if}
  </div>
</dialog>

<style>
  dialog { --top: min(12dvh, 100px); width: min(100%, 460px); max-width: none; max-height: calc(100dvh - 2 * var(--top)); margin: var(--top) auto auto; padding: 0; border: 0; border-radius: 16px; background: var(--bar); color: var(--ink); overflow: hidden; outline: none; }
  dialog[open] { display: flex; flex-direction: column; }
  dialog::backdrop { background: rgb(10 14 16 / 0.5); }
  header { flex: none; display: flex; align-items: center; padding: 8px; }
  /* Scrolls instead of the dialog, so its scrollbar isn't mistaken for a click next to the dialog. */
  .page { flex: 1; min-height: 0; overflow: hidden auto; overscroll-behavior: contain; padding: 0 20px 8px; }
  h1 { flex: 1; margin: 0 0 0 12px; font-size: 20px; font-weight: 650; }
  header .icon-button + h1 { margin-left: 4px; }
  h2 { margin: 0; font-size: 16px; font-weight: 600; }
  section { display: grid; gap: 10px; justify-items: start; padding: 8px 0 16px; }
  section + section { border-top: 1px solid var(--line); padding-top: 16px; }
  /* The rows reach the edges of the dialog, so that all of it can be pressed. */
  nav { margin: 8px -20px 0; }
  .row { width: 100%; min-height: 60px; padding: 8px 20px; display: flex; align-items: center; justify-content: space-between; gap: 12px; text-align: left; border-top: 1px solid var(--line); }
  .row :global(svg) { flex: none; color: var(--quiet); }
  .row:focus-visible { outline-offset: -2px; }
  p { margin: 0; font-size: 15px; color: var(--quiet); overflow-wrap: anywhere; }
  p.danger { scroll-margin-bottom: 16px; color: var(--danger); }
  ul { width: 100%; margin: 0; padding: 0; list-style: none; display: grid; gap: 10px; }
  li { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 40px; }
  li span { min-width: 0; overflow-wrap: anywhere; }
  li button { flex: none; }
  small { display: block; font-size: 13px; color: var(--quiet); }
  form { padding: 8px 0 16px; display: grid; gap: 12px; justify-items: start; }
  label { width: 100%; display: grid; gap: 4px; font-size: 14px; }
  .check { width: auto; display: flex; align-items: center; gap: 8px; min-height: 32px; cursor: pointer; }
  .check input { width: 18px; height: 18px; margin: 0; accent-color: var(--marigold); }
  form button { min-height: 44px; }
  .qr { width: 220px; border-radius: 10px; overflow: hidden; background: #fff; }
  .qr :global(svg) { display: block; }
  .address { color: var(--ink); }
  dl { width: 100%; margin: 0; padding: 12px 14px; box-sizing: border-box; border-radius: 10px; background: var(--field); }
  dt { font-size: 13px; color: var(--quiet); }
  dd { margin: 2px 0 0; font-size: 15px; overflow-wrap: anywhere; }
  dd + dt { margin-top: 10px; }
  @media (hover: hover) {
    .row:hover { background: var(--field); }
  }
  @media (max-width: 520px) {
    dialog { width: 100%; height: 100%; max-height: none; margin: 0; border-radius: 0; }
    header { padding-top: calc(8px + env(safe-area-inset-top)); }
    .page { padding-bottom: calc(8px + env(safe-area-inset-bottom)); }
  }
  @media (pointer: coarse) {
    .page button { min-height: 44px; }
  }
</style>
