<script lang="ts">
  import { key, setKey, type SignedIn } from "../lib/account";
  import { api } from "../lib/api";
  import { store } from "../lib/store.svelte";
  import { setSignedOutHandler, start, stop } from "../lib/sync";
  import type { Me } from "../lib/types";
  import { ui } from "../lib/ui.svelte";
  import Ask from "./Ask.svelte";
  import Main from "./Main.svelte";
  import SignIn from "./SignIn.svelte";

  /** An open dialog covers everything outside of it, so the toast has to be inside. */
  const onTop = (el: HTMLElement) => void [...document.querySelectorAll("dialog[open]")].at(-1)?.append(el);

  let signIn = $state(!store.me || !key);

  async function boot() {
    if (!store.me || !key) return;
    await store.load();
    void start(store.me);
    // Renews the cookie and picks up a changed name. Not needed to show anything.
    void api<Me>("GET", "/api/me").then((me) => (store.me = me), () => {});
  }
  void boot();

  setSignedOutHandler(() => {
    // Local data stays until someone signs in, so unsent messages survive an expired session.
    signIn = true;
    ui.say("Please sign in again");
  });

  async function signedIn({ me, key }: SignedIn) {
    // Another account must never see, or send, what the previous one left on this device.
    if (store.me && store.me.id !== me.id) await stop();
    setKey(key);
    signIn = false;
    store.me = me;
    await store.load();
    await start(me);
    store.snapshot();
  }
</script>

{#if signIn}
  <SignIn done={signedIn} />
{:else}
  <Main signedOut={() => (signIn = true)} />
{/if}
{#if ui.asking}<Ask {...ui.asking} />{/if}
{#if ui.toast}{#key ui.toast}<div class="toast" role="status" {@attach onTop}>{ui.toast}</div>{/key}{/if}

<style>
  .toast {
    position: fixed; left: 50%; bottom: calc(84px + env(safe-area-inset-bottom)); translate: -50% 0; z-index: 30;
    max-width: calc(100% - 32px); padding: 10px 16px; border-radius: 10px; background: #1c2326; color: #fff; font-size: 15px; width: max-content;
  }
</style>
