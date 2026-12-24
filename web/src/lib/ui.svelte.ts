import type { FileInfo, Message } from "./types";

/** Screen state shared between components. None of it is stored. */
class Ui {
  editing = $state.raw<Message | null>(null);
  selected = $state.raw<Set<string>>(new Set());
  menu = $state.raw<{ message: Message; file?: FileInfo; x: number; y: number } | null>(null);
  viewing = $state.raw<FileInfo | null>(null);
  settings = $state(false);
  toast = $state("");
  highlight = $state("");
  asking = $state.raw<{ text: string; yes: string; answer: (ok: boolean) => void } | null>(null);

  private timer = 0;
  say(text: string) {
    this.toast = text;
    clearTimeout(this.timer);
    this.timer = window.setTimeout(() => (this.toast = ""), 3500);
  }

  /** Instead of confirm(), which the macOS app's webview answers with "no" without showing anything. */
  ask(text: string, yes: string) {
    return new Promise<boolean>((resolve) => {
      this.asking = { text, yes, answer: (ok) => ((this.asking = null), resolve(ok)) };
    });
  }

  toggle(id: string) {
    const s = new Set(this.selected);
    if (!s.delete(id)) s.add(id);
    this.selected = s;
  }
}

export const ui = new Ui();
