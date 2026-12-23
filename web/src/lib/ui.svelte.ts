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

  private timer = 0;
  say(text: string) {
    this.toast = text;
    clearTimeout(this.timer);
    this.timer = window.setTimeout(() => (this.toast = ""), 3500);
  }

  toggle(id: string) {
    const s = new Set(this.selected);
    if (!s.delete(id)) s.add(id);
    this.selected = s;
  }
}

export const ui = new Ui();
