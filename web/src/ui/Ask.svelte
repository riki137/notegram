<script lang="ts">
  let { text, yes, answer }: { text: string; yes: string; answer: (ok: boolean) => void } = $props();

  const show = (d: HTMLDialogElement) => d.showModal();
</script>

<dialog role="alertdialog" aria-labelledby="ask" {@attach show} onclose={(e) => answer(e.currentTarget.returnValue === "yes")}>
  <form method="dialog">
    <p id="ask">{text}</p>
    <button class="secondary" value="">Cancel</button>
    <button class="secondary danger" value="yes">{yes}</button>
  </form>
</dialog>

<style>
  dialog { width: min(100% - 32px, 360px); padding: 20px; border: 0; border-radius: 16px; background: var(--bar); color: var(--ink); }
  dialog::backdrop { background: rgb(10 14 16 / 0.5); }
  form { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 10px; }
  p { width: 100%; margin: 0 0 8px; }
</style>
