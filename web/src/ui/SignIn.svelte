<script lang="ts">
  import { api, ApiError, deviceName, isDesktop, server, setServer } from "../lib/api";
  import type { Me } from "../lib/types";

  let { done }: { done: (me: Me) => void } = $props();

  let setup = $state(false);
  let url = $state(server.url);
  let name = $state("");
  let password = $state("");
  let error = $state("");
  let busy = $state(false);
  let known = $state(!isDesktop);
  const code = location.pathname === "/pair" ? location.hash.slice(1) : "";
  const android = /Android/.test(navigator.userAgent);

  interface Session { user: Me; token?: string; media_key?: string }

  function accept(s: Session) {
    if (s.token) setServer({ url: server.url, token: s.token, media_key: s.media_key! });
    if (code) history.replaceState(null, "", "/");
    done(s.user);
  }

  async function run(f: () => Promise<void>) {
    busy = true;
    error = "";
    try {
      await f();
    } catch (e) {
      error = e instanceof ApiError ? e.message : "The server can't be reached. Check the address and your connection.";
    }
    busy = false;
  }

  const check = async () => {
    const s = await api("GET", "/api/status");
    if (s.app !== "notessimo") throw new ApiError(0, "There is no Notessimo server at this address.");
    setup = s.needs_setup;
    known = true;
  };

  const claim = () =>
    run(async () => accept(await api<Session>("POST", "/api/pair/claim", { code, device: deviceName(), native: isDesktop })));

  const submit = (e: SubmitEvent) => {
    e.preventDefault();
    void run(async () => {
      if (!known) {
        const address = url.trim().replace(/\/+$/, "");
        setServer({ url: /^https?:\/\//.test(address) ? address : `https://${address}`, token: "", media_key: "" });
        url = server.url;
        return check();
      }
      const body = { name, password, device: deviceName(), native: isDesktop };
      accept(await api<Session>("POST", setup ? "/api/setup" : "/api/login", body));
    });
  };

  if (!isDesktop && !code) void run(check);
</script>

<main>
  <form onsubmit={submit}>
    <img src="/icon.svg" alt="" width="72" height="72" />
    <h1>{setup ? "Create your account" : "Notessimo"}</h1>
    {#if code}
      <p>Sign in on this device?</p>
      {#if android}
        <a class="primary" href="intent://pair?server={encodeURIComponent(location.origin)}&code={code}#Intent;scheme=notessimo;package=io.github.riki137.notessimo;end">Open the Android app</a>
        <button class="secondary" type="button" onclick={claim} disabled={busy}>Use it in this browser</button>
      {:else}
        <button class="primary" type="button" onclick={claim} disabled={busy}>Sign in</button>
      {/if}
    {:else if !known}
      <label>Server address <input class="field" bind:value={url} placeholder="notes.example.com" autocapitalize="off" spellcheck="false" required /></label>
      <button class="primary" disabled={busy}>Continue</button>
    {:else}
      {#if setup}<p>This is the first account on this server. You can add more people later in Settings.</p>{/if}
      <label>Name <input class="field" bind:value={name} autocomplete="username" autocapitalize="off" spellcheck="false" maxlength="64" required /></label>
      <label>Password <input class="field" type="password" bind:value={password} autocomplete={setup ? "new-password" : "current-password"} minlength={setup ? 8 : undefined} required /></label>
      <button class="primary" disabled={busy}>{setup ? "Create account" : "Sign in"}</button>
      {#if isDesktop}<button class="secondary" type="button" onclick={() => (known = false)}>Use another server</button>{/if}
    {/if}
    {#if error}<p class="error" role="alert">{error}</p>{/if}
  </form>
</main>

<style>
  main { flex: 1; display: grid; place-items: center; overflow: auto; padding: 24px; background: var(--bar); }
  form { width: min(100%, 340px); display: flex; flex-direction: column; gap: 16px; }
  h1 { margin: 0; font-size: 26px; font-weight: 650; letter-spacing: -0.01em; }
  p { margin: 0; color: var(--quiet); }
  label { display: grid; gap: 6px; font-size: 15px; }
  a.primary { display: grid; place-items: center; text-decoration: none; }
  .error { color: var(--danger); }
</style>
