// Project descriptions and changelogs (Markdown, often with embedded HTML) as simple, safe HTML, ported from the
// Swing launcher's Markdown: everything is escaped first, then only headings, emphasis, code, lists, quotes, rules and
// https links are rebuilt. Raw HTML tags of the source are dropped (their text stays) and images become their alt
// text, so the page never loads anything from the network by itself. Links are opened by Rust only, after it checked
// that the platform's own answer contains them.

const LINK = /\[([^\]]{0,300})\]\((https:\/\/[^)\s]{1,500})\)/g;
const IMAGE = /!\[([^\]]{0,200})\]\([^)]{0,600}\)/g;
const TAG = /<[^>]{0,2000}>/g;
const HTML_IMG_ALT = /<img[^>]*alt="([^"]{0,200})"[^>]*>/gi;

export function escape(s: string): string {
  let out = "";
  for (const c of s) {
    switch (c) {
      case "<":
        out += "&lt;";
        break;
      case ">":
        out += "&gt;";
        break;
      case "&":
        out += "&amp;";
        break;
      case '"':
        out += "&quot;";
        break;
      default:
        if (c >= " " || c === "\t") out += c;
    }
  }
  return out;
}

function format(escaped: string): string {
  return escaped
    .replace(/`([^`]{1,200})`/g, "<code>$1</code>")
    .replace(/\*\*([^*]{1,500})\*\*/g, "<b>$1</b>")
    .replace(/__([^_]{1,500})__/g, "<b>$1</b>")
    .replace(/(?<![*\w])\*([^*]{1,500})\*(?!\*)/g, "<i>$1</i>")
    .replace(/(?<![_\w])_([^_]{1,500})_(?![_\w])/g, "<i>$1</i>")
    .replace(/~~([^~]{1,500})~~/g, "<s>$1</s>");
}

/** Inline formatting on escaped text: images to alt text, https links, code, bold, italic. */
function inline(s: string): string {
  const t = s.replace(IMAGE, (_m, alt: string) => (alt.trim() ? `_${alt}_` : ""));
  let out = "";
  let last = 0;
  for (const m of t.matchAll(LINK)) {
    out += format(escape(t.substring(last, m.index)));
    out += `<a href="${escape(m[2])}">${format(escape(m[1]))}</a>`;
    last = m.index! + m[0].length;
  }
  return out + format(escape(t.substring(last)));
}

export function markdownToHtml(md: string | null | undefined): string {
  if (!md || !md.trim()) return "";
  let src = md.replace(/\r/g, "");
  src = src.replace(HTML_IMG_ALT, (_m, alt: string) => (alt.trim() ? `\n_${alt}_\n` : ""));
  src = src.replace(/<br\s*\/?>/gi, "\n").replace(/<\/p>|<\/h[1-6]>|<\/div>|<\/li>/gi, "\n");
  src = src.replace(TAG, "");
  src = src.replace(/&nbsp;/g, " ").replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"');
  let out = "";
  let inCode = false;
  let list: string | null = null;
  let para = "";
  const flush = () => {
    if (para) {
      out += `<p>${inline(para)}</p>`;
      para = "";
    }
  };
  const closeList = () => {
    if (list) out += `</${list}>`;
    list = null;
  };
  for (const raw of src.split("\n")) {
    const line = raw.trimEnd();
    if (line.trim().startsWith("```")) {
      flush();
      closeList();
      out += inCode ? "</pre>" : "<pre>";
      inCode = !inCode;
      continue;
    }
    if (inCode) {
      out += escape(line) + "\n";
      continue;
    }
    const t = line.trim();
    if (!t) {
      flush();
      closeList();
      continue;
    }
    const h = /^(#{1,6})\s+(.*)$/.exec(t);
    if (h) {
      flush();
      closeList();
      const level = Math.min(4, h[1].length + 1);
      out += `<h${level}>${inline(h[2].replace(/#+$/, "").trim())}</h${level}>`;
      continue;
    }
    if (/^(-{3,}|\*{3,}|_{3,})$/.test(t)) {
      flush();
      closeList();
      out += "<hr>";
      continue;
    }
    const ul = /^[-*+]\s+(.*)$/.exec(t);
    const ol = /^\d{1,3}[.)]\s+(.*)$/.exec(t);
    if (ul || ol) {
      flush();
      const want = ul ? "ul" : "ol";
      if (want !== list) {
        closeList();
        out += `<${want}>`;
        list = want;
      }
      out += `<li>${inline((ul ?? ol)![1])}</li>`;
      continue;
    }
    if (t.startsWith(">")) {
      flush();
      closeList();
      out += `<blockquote>${inline(t.replace(/^>+\s?/, ""))}</blockquote>`;
      continue;
    }
    para = para ? `${para} ${t}` : t;
  }
  flush();
  closeList();
  if (inCode) out += "</pre>";
  return out;
}
