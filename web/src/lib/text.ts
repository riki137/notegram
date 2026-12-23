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

/** One to three emoji and nothing else are shown large. */
export function isBigEmoji(body: string) {
  const s = body.trim();
  if (!s || s.length > 40 || !/\p{Extended_Pictographic}|\p{Regional_Indicator}/u.test(s)) return false;
  if (/[^\p{Emoji}\p{Emoji_Component}\u200d\ufe0f\s]|[0-9#*]/u.test(s)) return false;
  return [...new Intl.Segmenter().segment(s.replace(/\s/g, ""))].length <= 3;
}
