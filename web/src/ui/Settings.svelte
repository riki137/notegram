<script lang="ts">
  import { renderSVG } from "uqr";
  import { api, ApiError, server, setServer } from "../lib/api";
  import { store } from "../lib/store.svelte";
  import { stop } from "../lib/sync";
  import { ui } from "../lib/ui.svelte";
  import Icon from "./Icon.svelte";

  let { signedOut }: { signedOut: () => void } = $props();

  interface Session { id: number; device: string; last_seen: number; current: boolean }
  interface User { id: number; name: string; is_admin: boolean }

  let sessions = $state.raw<Session[]>([]);
  let users = $state.raw<User[]>([]);
  let qr = $state("");
  let error = $state("");
  let old = $state("");
  let fresh = $state("");
  let name = $state("");
  let password = $state("");

  const origin = server.url || location.origin;
  const at = new URL(origin);
  const local = /^(localhost|127\..*|\[::1\]|0\.0\.0\.0)$/.test(at.hostname);

  async function run(f: () => Promise<unknown>) {
    error = "";
    try {
      await f();
    } catch (e) {
      error = e instanceof ApiError ? e.message : "The server can't be reached.";
    }
  }
  const load = async () => {
    sessions = await api("GET", "/api/sessions");
    if (store.me?.is_admin) users = await api("GET", "/api/users");
  };
  void run(load);

  const pair = () =>
    run(async () => {
      const { code } = await api("POST", "/api/pair");
      // Generated here from our own address and a hex code, so it is safe to insert as markup.
      qr = renderSVG(`${origin}/pair#${code}`, { border: 2 });
      setTimeout(() => (qr = ""), 300_000);
    });

  const submit = (f: () => Promise<unknown>) => (e: SubmitEvent) => (e.preventDefault(), run(f));
  const changePassword = submit(async () => {
    await api("POST", "/api/password", { old, new: fresh });
    old = fresh = "";
    ui.say("Password changed. Other devices were signed out.");
    await load();
  });
  const addUser = submit(async () => {
    await api("POST", "/api/users", { name, password });
    ui.say(`Added ${name}`);
    name = password = "";
    await load();
  });

  async function signOut() {
    const unsent = store.outbox.length;
    if (unsent && !confirm("Some messages haven't been saved to the server yet and will be lost. Sign out anyway?")) return;
    await api("POST", "/api/logout").catch(() => {});
    setServer({ url: server.url, token: "", media_key: "" });
    localStorage.removeItem("draft");
    ui.settings = false;
    await stop();
    signedOut();
  }

  const show = (d: HTMLDialogElement) => d.showModal();
  const seen = (t: number) => new Date(t).toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
</script>

<dialog aria-labelledby="settings-title" {@attach show} onclose={() => (ui.settings = false)} onpointerdown={(e) => e.target === e.currentTarget && (ui.settings = false)}>
  <div class="page">
    <header><h1 id="settings-title">Settings</h1><button class="icon-button" aria-label="Close" onclick={() => (ui.settings = false)}><Icon name="close" /></button></header>
    {#if error}<p class="error" role="alert">{error}</p>{/if}

    <section>
      <h2>Add your phone</h2>
      {#if local}
        <p>You are using Notegram at <span class="address">{at.host}</span>, which only works on this computer. Open it at an address your phone can reach, and the code to scan will be here. For example:</p>
        <dl>
          <dt>On your Wi-Fi, with this computer's IP address</dt>
          <dd>http://192.168.1.20{at.port && `:${at.port}`}</dd>
          <dt>From anywhere, with your own domain</dt>
          <dd>https://notes.example.com</dd>
        </dl>
      {:else if qr}
        <div class="qr">{@html qr}</div>
        <p>Scan it with the phone's camera. The code works once, for 5 minutes.</p>
      {:else}
        <p>Sign in on another device by scanning a code instead of typing the address and password.</p>
        <button class="primary" onclick={pair}>Show code</button>
      {/if}
    </section>

    <section>
      <h2>Devices</h2>
      <ul>
        {#each sessions as s (s.id)}
          <li><span>{s.device || "Unknown device"}<small>{s.current ? "This device" : `Last used ${seen(s.last_seen)}`}</small></span>
            {#if !s.current}<button class="secondary" onclick={() => run(async () => (await api("DELETE", `/api/sessions/${s.id}`), load()))}>Sign out</button>{/if}</li>
        {/each}
      </ul>
    </section>

    <section>
      <h2>Password</h2>
      <form onsubmit={changePassword}>
        <input type="text" value={store.me?.name} autocomplete="username" hidden />
        <label>Current password <input class="field" type="password" bind:value={old} autocomplete="current-password" required /></label>
        <label>New password <input class="field" type="password" bind:value={fresh} autocomplete="new-password" minlength="8" required /></label>
        <button class="secondary">Change password</button>
      </form>
    </section>

    {#if store.me?.is_admin}
      <section>
        <h2>People</h2>
        <p>Everyone has their own private notes.</p>
        <ul>
          {#each users as u (u.id)}
            <li><span>{u.name}{#if u.is_admin}<small>Admin</small>{/if}</span>
              {#if u.id !== store.me.id}<button class="secondary" onclick={() => confirm(`Remove ${u.name} and delete all their notes and files?`) && run(async () => (await api("DELETE", `/api/users/${u.id}`), load()))}>Remove</button>{/if}</li>
          {/each}
        </ul>
        <form onsubmit={addUser}>
          <label>Name <input class="field" bind:value={name} autocomplete="off" autocapitalize="off" maxlength="64" required /></label>
          <label>Password <input class="field" type="password" bind:value={password} autocomplete="new-password" minlength="8" required /></label>
          <button class="secondary">Add person</button>
        </form>
      </section>
    {/if}

    <section>
      <p>Signed in as {store.me?.name}</p>
      <button class="secondary danger" onclick={signOut}>Sign out</button>
    </section>
  </div>
</dialog>

<style>
  dialog { width: min(100%, 460px); max-width: none; max-height: min(100dvh, 760px); margin: auto; padding: 0; border: 0; border-radius: 16px; background: var(--bar); color: var(--ink); }
  dialog::backdrop { background: rgb(10 14 16 / 0.5); }
  .page { padding: 0 20px 20px; }
  header { position: sticky; top: 0; z-index: 1; display: flex; align-items: center; margin-right: -12px; padding-top: 8px; background: var(--bar); }
  h1 { flex: 1; margin: 0; font-size: 20px; font-weight: 650; }
  h2 { margin: 0; font-size: 16px; font-weight: 600; }
  section { display: grid; gap: 10px; justify-items: start; padding: 16px 0; }
  section + section { border-top: 1px solid var(--line); }
  p { margin: 0; font-size: 15px; color: var(--quiet); }
  ul { width: 100%; margin: 0; padding: 0; list-style: none; display: grid; gap: 10px; }
  li { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
  small { display: block; font-size: 13px; color: var(--quiet); }
  form { width: 100%; display: grid; gap: 10px; justify-items: start; }
  label { width: 100%; display: grid; gap: 4px; font-size: 14px; }
  .qr { width: 220px; border-radius: 10px; overflow: hidden; background: #fff; }
  .qr :global(svg) { display: block; }
  .address { color: var(--ink); }
  dl { width: 100%; margin: 0; padding: 12px 14px; box-sizing: border-box; border-radius: 10px; background: var(--field); }
  dt { font-size: 13px; color: var(--quiet); }
  dd { margin: 2px 0 0; font-size: 15px; overflow-wrap: anywhere; }
  dd + dt { margin-top: 10px; }
  .error, .danger { color: var(--danger); }
  @media (max-width: 520px) {
    dialog { width: 100%; height: 100%; max-height: none; border-radius: 0; }
    .page { padding-top: env(safe-area-inset-top); padding-bottom: calc(20px + env(safe-area-inset-bottom)); }
  }
</style>
