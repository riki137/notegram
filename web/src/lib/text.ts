export type Part = { kind: "text" | "code" | "block"; text: string } | { kind: "link"; text: string; url: string };

const TOKEN = /```(?:[\w+-]*\n)?([\s\S]+?)```|`([^`\n]+)`|((?:https?:\/\/|www\.)[^\s<>"]+)/g;

/** Splits a message into plain text, code and links. The result is rendered as elements, never as HTML. */
export function parse(body: string): Part[] {
  const parts: Part[] = [];
  let at = 0;
  const text = (to: number) => to > at && parts.push({ kind: "text", text: body.slice(at, to) });
  for (const m of body.matchAll(TOKEN)) {
    text(m.index);
    at = m.index + m[0].length;
    if (m[1] !== undefined) {
      parts.push({ kind: "block", text: m[1].replace(/\n$/, "") });
      if (body[at] === "\n") at++;
    } else if (m[2] !== undefined) parts.push({ kind: "code", text: m[2] });
    else {
      const url = trimLink(m[3]);
      at -= m[3].length - url.length;
      parts.push({ kind: "link", text: url, url: url.startsWith("www.") ? `https://${url}` : url });
    }
  }
  text(body.length);
  return parts;
}

/** "(see https://a.b/c)." links to https://a.b/c, while https://a.b/x_(y) keeps its bracket. */
function trimLink(url: string) {
  for (;;) {
    const last = url.at(-1)!;
    if (/[.,;:!?'"*]/.test(last) || (last === ")" && url.split(")").length > url.split("(").length)) url = url.slice(0, -1);
    else return url;
  }
}

/** The address, when the message is a single link and nothing else. */
export function onlyLink(body: string) {
  const url = body.trim();
  if (!/^(https?:\/\/|www\.)[^\s<>"]+$/.test(url) || trimLink(url) !== url) return null;
  return url.startsWith("www.") ? `https://${url}` : url;
}

/** One to three emoji and nothing else are shown large. */
export function isBigEmoji(body: string) {
  const s = body.trim();
  if (!s || s.length > 40 || !/\p{Extended_Pictographic}|\p{Regional_Indicator}/u.test(s)) return false;
  if (/[^\p{Emoji}\p{Emoji_Component}\u200d\ufe0f\s]|[0-9#*]/u.test(s)) return false;
  return [...new Intl.Segmenter().segment(s.replace(/\s/g, ""))].length <= 3;
}

const fold = (s: string) => s.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase();
const WORD = /[\p{L}\p{N}\p{M}]+/gu;
const words = (s: string) => (s.match(WORD) ?? []).map(fold).filter(Boolean);

/** Every word has to be the beginning of some word in the text, without accents: "zlt ko" finds "Žltý kôň". */
export function matcher(query: string) {
  const wanted = words(query);
  return (text: string) => {
    const all = words(text);
    return wanted.length > 0 && wanted.every((q) => all.some((w) => w.startsWith(q)));
  };
}

/** Where the search matched, as [start, end]. The same rules as `matcher`. */
export function matches(text: string, query: string): [number, number][] {
  const terms = words(query).sort((a, b) => b.length - a.length);
  const found: [number, number][] = [];
  for (const { 0: word, index } of text.matchAll(WORD)) {
    const term = terms.find((t) => fold(word).startsWith(t));
    if (!term) continue;
    let end = word.length;
    while (fold(word.slice(0, end)).length > term.length) end--;
    found.push([index, index + end]);
  }
  return found;
}

/** Every second piece is a match. */
export function split(text: string, query: string): string[] {
  const pieces: string[] = [];
  let at = 0;
  for (const [start, end] of query ? matches(text, query) : []) {
    pieces.push(text.slice(at, start), text.slice(start, end));
    at = end;
  }
  return [...pieces, text.slice(at)];
}
