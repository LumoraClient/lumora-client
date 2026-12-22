// Article texts as safe HTML: the changelog's inline markup, and Mojang's patch notes reduced to simple text markup.
import { escape } from "./markdown";

/** `**bold**` and `` `code` ``; everything else is escaped. */
export function inline(s: string): string {
  return escape(s)
    .replace(/\*\*(.+?)\*\*/g, "<b>$1</b>")
    .replace(/`([^`]+)`/g, "<code>$1</code>");
}

/** Bullet list; items starting with two spaces are nested under the item before. */
export function list(items: string[]): string {
  const top: { text: string; sub: string[] }[] = [];
  for (const item of items) {
    const parent = top[top.length - 1];
    if (item.startsWith("  ") && parent) parent.sub.push(item);
    else top.push({ text: item, sub: [] });
  }
  const li = (text: string, more = "") => `<li>${inline(text.trim())}${more}</li>`;
  return `<ul>${top.map((i) => li(i.text, i.sub.length ? `<ul>${i.sub.map((s) => li(s)).join("")}</ul>` : "")).join("")}</ul>`;
}

const KEEP = new Set("p br hr h1 h2 h3 h4 h5 h6 ul ol li b strong i em u s code pre blockquote table thead tbody tr th td".split(" "));
const DROP = new Set("script style iframe object embed form template noscript svg math head title".split(" "));

/** Keeps the listed text tags without any attribute, drops active content, and unwraps everything else (links too). */
export function sanitize(html: string): string {
  const out = (node: Node): string => {
    if (node.nodeType === Node.TEXT_NODE) return escape(node.textContent ?? "");
    if (!(node instanceof Element)) return "";
    const tag = node.localName;
    if (DROP.has(tag)) return "";
    if (tag === "br" || tag === "hr") return `<${tag}>`;
    const inner = Array.from(node.childNodes, out).join("");
    return KEEP.has(tag) ? `<${tag}>${inner}</${tag}>` : inner;
  };
  // a parsed document is inert: nothing in it runs or loads
  return Array.from(new DOMParser().parseFromString(html, "text/html").body.childNodes, out).join("");
}
