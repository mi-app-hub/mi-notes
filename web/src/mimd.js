// mi. Notes' Markdown to and from the editor's document (TipTap / ProseMirror JSON). The same Markdown the app writes
// and reads (app/src/main/java/com/jlees/minotes/notes/Markdown.kt), line for line, so a note edited here comes back to
// the phone exactly as it was; both are checked against the same samples (web/test/fixtures, MarkdownFixturesTest).
//   - each line is a paragraph; "# ", "## ", "### " are the text styles Title, Heading and Subheading
//   - lists: "- ", "1. ", "- [ ] ", indented 2 spaces a level (numbers 3); quotes "> ", callouts "> [!NOTE]", code ```
//   - inline: **bold**, *italic*, ~~strike~~, `code`, <u>, <mark> / <mark style="background:#…">, and a colour and a
//     size in one <span style="color:#…;font-size:1.3em">; an alignment wraps the line in <p align> / <hN align>
// The note's title is its first line, "# Title", kept apart from the body ([parse], [serialize]).

const DEFAULT_MARK = "#FFD43B";
const MARKDOWN_START = /^(#{1,6}( |$)|[-+] |\d+\. |-{3,}$|\*{3,}$|_{3,}$|>|```)/;
const CHECK_ITEM = /^[-*+] \[([ xX])] /;
const BULLET_ITEM = /^[-*+] /;
const NUMBER_ITEM = /^\d+[.)] /;
const HEADING = /^(#{1,6}) /;
const DIVIDER_LINE = /^(-{3,}|\*{3,}|_{3,})$/;
const CALLOUT_LINE = /^>\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*$/i;
const ALIGNED = /^<(p|h([1-3])) align="(center|right)">(.*)<\/(?:p|h[1-3])>$/;
const UNTITLED_NAME = /^Untitled( \d+)?$/;

// ------------------------------------------------------------------------------------------------ Markdown → document

/**
 * A note's Markdown as { title, doc }: a leading "# " line is its title, else [fallbackTitle] (its file's name), except
 * the "Untitled" mi.'s export names an untitled note, which comes back without one (as the app's markdownToNote).
 */
export function parse(md, fallbackTitle = "") {
  const lines = md.replace(/\r\n/g, "\n").replace(/^\n+/, "").split("\n");
  let title, rest;
  if ((lines[0] || "").startsWith("# ")) {
    title = lines[0].slice(2).trim();
    rest = lines.slice(1);
    while (rest.length && !rest[0].trim()) rest.shift();
  } else {
    title = UNTITLED_NAME.test(fallbackTitle.trim()) ? "" : fallbackTitle;
    rest = lines;
  }
  const blocks = toBlocks(records(rest.join("\n")));
  return {
    title,
    doc: { type: "doc", content: [{ type: "title", content: title ? [{ type: "text", text: title }] : [] }, ...(blocks.length ? blocks : [{ type: "paragraph" }])] },
  };
}

// a picture or PDF in a note: a line of its own where it sits, blank lines around it (the app's noteToMarkdown):
// ![name](attachments/<file>) for a picture, [name](attachments/<file>) for a PDF
const ATTACHMENT_LINE = /^!?\[([^\]]*)]\(attachments\/([A-Za-z0-9_-]{1,64}\.(?:jpg|jpeg|png|webp|gif|pdf))\)$/i;

/** The attachments ({ file, name }) in a note's Markdown, in order (for its card). */
export const attachmentsIn = (md) => md.split("\n").map((l) => ATTACHMENT_LINE.exec(l.trim())).filter(Boolean).map((m) => ({ file: m[2], name: m[1] }));

/** Whether an attachment is a PDF (else a picture). */
export const isPdf = (a) => /\.pdf$/i.test(a.file);

/** A name as it can sit in Markdown's [name](…): no brackets or line breaks, at most 120 characters (the app's cleanName). */
export const cleanName = (name) => name.replace(/[[\]\r\n]/g, " ").replace(/ {2,}/g, " ").trim().slice(0, 120);

/** The body's lines as the app reads them: one record per paragraph (or divider), with its list, block, heading, alignment. */
function records(md) {
  const all = md.replace(/\r\n/g, "\n").split("\n");
  const lines = []; // { text, block, raw } or { divider: true }
  let k = 0;
  while (k < all.length) {
    const l = all[k], t = l.trim();
    if (t.startsWith("```")) {
      k++;
      while (k < all.length && all[k].trim() !== "```") { lines.push({ text: all[k], block: "code", raw: true }); k++; }
      k++;
      continue;
    }
    if (t.startsWith(">")) {
      const callout = CALLOUT_LINE.test(t);
      if (callout) k++;
      while (k < all.length && all[k].trim().startsWith(">")) {
        lines.push({ text: all[k].trim().replace(/^>/, "").replace(/^ /, ""), block: callout ? "callout" : "quote" });
        k++;
      }
      if (k < all.length && !all[k].trim() && k + 1 < all.length) k++;
      continue;
    }
    const att = ATTACHMENT_LINE.exec(t);
    if (DIVIDER_LINE.test(t) || att) {
      const last = lines[lines.length - 1];
      if (last && !last.divider && last.text === "" && !last.block) lines.pop();
      lines.push(att ? { divider: true, attachment: { file: att[2], name: att[1] } } : { divider: true });
      k++;
      if (k < all.length && !all[k].trim()) k++;
      continue;
    }
    lines.push({ text: l });
    k++;
  }
  return lines.map((ln) => {
    if (ln.divider) return ln.attachment ? { divider: true, attachment: ln.attachment } : { divider: true };
    if (ln.raw) return { kind: "none", level: 0, block: "code", heading: 0, align: null, raw: ln.text };
    let line = ln.text.endsWith("  ") ? ln.text.slice(0, -2) : ln.text;
    const indent = line.length - line.replace(/^ +/, "").length;
    line = line.replace(/^ +/, "");
    let heading = 0, align = null, kind = "none", level = Math.min(Math.floor(indent / 2), 6), checked = false, m;
    if ((m = ALIGNED.exec(line))) { align = m[3]; heading = +m[2] || 0; line = m[4]; }
    else if ((m = CHECK_ITEM.exec(line))) { kind = "check"; checked = m[1] !== " "; line = line.slice(m[0].length); }
    else if ((m = BULLET_ITEM.exec(line))) { kind = "bullet"; line = line.slice(m[0].length); }
    else if ((m = NUMBER_ITEM.exec(line))) { kind = "number"; level = Math.min(Math.floor(indent / 3), 6); line = line.slice(m[0].length); }
    else if ((m = HEADING.exec(line))) { heading = Math.min(m[1].length, 3); line = line.slice(m[0].length); }
    if (kind === "none") level = 0;
    return { kind, level, checked, block: ln.block || null, heading, align, inline: inline(line, heading > 0) };
  });
}

const LIST_TYPE = { bullet: "bulletList", number: "orderedList", check: "taskList" };

/** Records as the editor's blocks: quotes, callouts and code grouped, lists nested by their level. */
function toBlocks(recs) {
  const out = [];
  let i = 0;
  while (i < recs.length) {
    const b = recs[i].divider ? null : recs[i].block;
    let j = i;
    while (j < recs.length && (recs[j].divider ? null : recs[j].block) === b) j++;
    const run = recs.slice(i, j);
    if (b === "code") out.push({ type: "codeBlock", attrs: { language: null }, content: run.some((r) => r.raw) ? [{ type: "text", text: run.map((r) => r.raw).join("\n") }] : [] });
    else if (b) out.push({ type: b === "callout" ? "callout" : "blockquote", content: plainBlocks(run) });
    else out.push(...plainBlocks(run));
    i = j;
  }
  return out;
}

function plainBlocks(recs) {
  const out = [];
  let stack = []; // the lists open, outermost first: { type, node }
  for (const r of recs) {
    if (r.divider || r.kind === "none") {
      stack = [];
      if (r.divider) { out.push(r.attachment ? { type: "attachment", attrs: { ...r.attachment } } : { type: "horizontalRule" }); continue; }
      const attrs = { textAlign: r.align === "center" ? "center" : r.align === "right" ? "right" : null };
      const content = r.inline.length ? r.inline : undefined;
      out.push(r.heading ? { type: "heading", attrs: { level: r.heading, ...attrs }, content } : { type: "paragraph", attrs, content });
      continue;
    }
    const type = LIST_TYPE[r.kind];
    const level = Math.min(r.level, stack.length); // a level can't skip one: it nests under the last item
    while (stack.length > level + 1) stack.pop();
    if (stack.length === level + 1 && stack[level].type !== type) stack.pop();
    while (stack.length < level + 1) {
      const list = { type, content: [] };
      if (!stack.length) out.push(list);
      else {
        const parent = stack[stack.length - 1].node;
        if (!parent.content.length) parent.content.push(item(r.kind, false, []));
        parent.content[parent.content.length - 1].content.push(list);
      }
      stack.push({ type, node: list });
    }
    stack[level].node.content.push(item(r.kind, r.checked, r.inline));
  }
  return out;
}

function item(kind, checked, inl) {
  const para = { type: "paragraph", content: inl.length ? inl : undefined };
  return kind === "check" ? { type: "taskItem", attrs: { checked }, content: [para] } : { type: "listItem", content: [para] };
}

// the inline markers, earliest first; ties go to the first listed (so ** wins over *), as the app's INLINE
const INLINE = [
  [/\*\*(.+?)\*\*/g, (m) => [{ type: "bold" }]],
  [/__(.+?)__/g, (m) => [{ type: "bold" }]],
  [/~~(.+?)~~/g, (m) => [{ type: "strike" }]],
  [/\*(.+?)\*/g, (m) => [{ type: "italic" }]],
  [/(?<![\w])_(.+?)_(?![\w])/g, (m) => [{ type: "italic" }]],
  [/`(.+?)`/g, (m) => [{ type: "code" }]],
  [/<u>(.+?)<\/u>/g, (m) => [{ type: "underline" }]],
  [/<mark>(.+?)<\/mark>/g, (m) => [{ type: "highlight", attrs: { color: DEFAULT_MARK } }]],
  [/==(.+?)==/g, (m) => [{ type: "highlight", attrs: { color: DEFAULT_MARK } }]],
];
const STYLE_TAG = /<(span|mark) style="([^"]*)">(.+?)<\/\1>/g;
const IMAGE_MD = /!\[([^\]]*)]\([^)]*\)/g;
/** The text sizes the size box offers, as a share of the page's 17 pt: a size read from anywhere stays inside them. */
const MIN_SIZE = 9 / 17, MAX_SIZE = 68 / 17;
const clampSize = (v) => Math.min(MAX_SIZE, Math.max(MIN_SIZE, v));

function findFrom(re, s, i) { re.lastIndex = i; return re.exec(s); }

/** A line's text as the editor's text nodes, each with its marks (the app's parseInline). */
export function inline(s, inHeading = false) {
  const out = [];
  const add = (text, marks) => {
    if (!text) return;
    const ms = inHeading ? marks.filter((m) => m.type !== "bold") : marks;
    const last = out[out.length - 1];
    if (last && JSON.stringify(last.marks || []) === JSON.stringify(ms)) last.text += text;
    else out.push(ms.length ? { type: "text", text, marks: ms } : { type: "text", text });
  };
  walk(s, [], add);
  return out;
}

function walk(s, marks, add) {
  let i = 0;
  while (i < s.length) {
    if (s[i] === "\\" && i + 1 < s.length) { add(s[i + 1], marks); i += 2; continue; }
    let best = null, kind = null;
    for (const [re, make] of INLINE) { const m = findFrom(re, s, i); if (m && (!best || m.index < best.index)) { best = m; kind = make; } }
    const st = findFrom(STYLE_TAG, s, i); if (st && (!best || st.index < best.index)) { best = st; kind = "style"; }
    const im = findFrom(IMAGE_MD, s, i); if (im && (!best || im.index < best.index)) { best = im; kind = "image"; }
    const esc = s.indexOf("\\", i), nextEscape = esc < 0 ? s.length : esc;
    if (!best || nextEscape < best.index) {
      const stop = Math.min(nextEscape, best ? best.index : s.length);
      add(s.slice(i, stop), marks); i = stop; continue;
    }
    add(s.slice(i, best.index), marks);
    if (kind === "image") add(best[1], marks);
    else if (kind === "style") {
      const style = best[2], extra = [];
      const color = /(?:^|;)\s*(color|background):\s*(#[0-9A-Fa-f]{6})/.exec(style);
      const size = /(?:^|;)\s*font-size:\s*([0-9.]+)em/.exec(style);
      if (best[1] === "mark") { if (color) extra.push({ type: "highlight", attrs: { color: color[2].toUpperCase() } }); }
      else {
        const attrs = {};
        if (color) attrs.color = color[2].toUpperCase();
        if (size && +size[1] > 0) attrs.fontSize = `${+clampSize(+size[1]).toFixed(3)}em`;
        if (Object.keys(attrs).length) extra.push({ type: "textStyle", attrs });
      }
      walk(best[3], mergeMarks(marks, extra), add);
    } else walk(best[1], mergeMarks(marks, kind(best)), add);
    i = best.index + best[0].length;
  }
}

/** [marks] with [extra] added (a textStyle joins the one already there: a colour inside a size, or the other way). */
function mergeMarks(marks, extra) {
  const out = marks.map((m) => ({ ...m, attrs: m.attrs ? { ...m.attrs } : undefined }));
  for (const e of extra) {
    const same = out.find((m) => m.type === e.type);
    if (!same) out.push(e);
    else if (e.attrs) same.attrs = { ...(same.attrs || {}), ...e.attrs };
  }
  return out.map((m) => (m.attrs === undefined ? { type: m.type } : m));
}

// ------------------------------------------------------------------------------------------------ document → Markdown

/** The editor's document as the note's Markdown: "# title", a blank line, the body (the app's noteToMarkdown). */
export function serialize(doc) {
  const [first, ...body] = doc.content || [];
  const title = first?.type === "title" ? textOf(first).trim() : "";
  const recs = [];
  flatten(first?.type === "title" ? body : doc.content || [], null, recs);
  // the editor always leaves a paragraph at the end to type in: an empty one there isn't part of the note
  while (recs.length && !recs[recs.length - 1].divider && recs[recs.length - 1].kind === "none" && !recs[recs.length - 1].block && !textOf({ content: recs[recs.length - 1].inline }).length) recs.pop();
  const md = toMarkdown(recs);
  return title ? `# ${title}\n\n${md}` : md.startsWith("# ") ? `# \n\n${md}` : md;
}

function textOf(node) { return (node.content || []).map((n) => n.text || "").join(""); }

function flatten(nodes, block, out) {
  for (const n of nodes) {
    switch (n.type) {
      case "paragraph": out.push({ kind: "none", level: 0, block, heading: 0, align: align(n), inline: n.content || [] }); break;
      case "heading": out.push({ kind: "none", level: 0, block, heading: Math.min(n.attrs?.level || 1, 3), align: align(n), inline: n.content || [] }); break;
      case "horizontalRule": out.push({ divider: true }); break;
      case "attachment": out.push({ divider: true, attachment: { file: n.attrs.file, name: n.attrs.name || "" } }); break;
      case "codeBlock": textOf(n).split("\n").forEach((l) => out.push({ kind: "none", level: 0, block: "code", heading: 0, align: null, raw: l })); break;
      case "blockquote": flatten(n.content || [], "quote", out); break;
      case "callout": flatten(n.content || [], "callout", out); break;
      case "bulletList": case "orderedList": case "taskList": list(n, 0, block, out); break;
      default: if (n.content) flatten(n.content, block, out);
    }
  }
}

function list(n, level, block, out) {
  const kind = n.type === "orderedList" ? "number" : n.type === "taskList" ? "check" : "bullet";
  for (const it of n.content || []) {
    let first = true;
    for (const c of it.content || []) {
      if (c.type === "bulletList" || c.type === "orderedList" || c.type === "taskList") list(c, Math.min(level + 1, 6), block, out);
      else if (c.type === "paragraph" || c.type === "heading") {
        out.push({ kind, level, checked: kind === "check" && !!it.attrs?.checked && first, block, heading: 0, align: null, inline: c.content || [] });
        first = false;
      } else flatten([c], block, out);
    }
  }
}

function align(n) { const a = n.attrs?.textAlign; return a === "center" ? "center" : a === "right" || a === "end" ? "right" : null; }
const empty = (r) => !r.divider && !(r.raw ?? textOf({ content: r.inline })).length;

/** Records as Markdown lines, exactly as the app's toMarkdown writes paragraphs. */
function toMarkdown(recs) {
  let out = "";
  const numbers = new Array(8).fill(0);
  const blockOf = (r) => (r && !r.divider ? r.block : null);
  recs.forEach((r, pi) => {
    if (pi > 0) out += "\n";
    if (r.divider) {
      if (pi > 0 && !empty(recs[pi - 1])) out += "\n";
      out += r.attachment ? `${isPdf(r.attachment) ? "" : "!"}[${r.attachment.name}](attachments/${r.attachment.file})` : "---";
      // (one blank line between two in a row: the next one puts it before itself)
      if (pi < recs.length - 1 && !empty(recs[pi + 1]) && !recs[pi + 1].divider) out += "\n";
      numbers.fill(0);
      return;
    }
    const kindHere = r.block, prevKind = pi > 0 ? blockOf(recs[pi - 1]) : null, nextKind = pi < recs.length - 1 ? blockOf(recs[pi + 1]) : null;
    if (kindHere === "code") {
      if (prevKind !== "code") out += "```\n";
      out += r.raw;
      if (nextKind !== "code") out += "\n```";
      numbers.fill(0);
      return;
    }
    if (kindHere === "quote") out += "> ";
    if (kindHere === "callout") out += prevKind === "callout" ? "> " : "> [!NOTE]\n> ";
    const level = Math.max(0, Math.min(r.level || 0, 7));
    if (r.kind === "number") { numbers[level]++; for (let l = level + 1; l < 8; l++) numbers[l] = 0; } else numbers.fill(0);
    const heading = r.kind === "none" ? r.heading : 0;
    const al = r.kind === "none" ? r.align : null;
    const line = inlineMarkdown(r.inline, r.kind === "none" && !heading && !al, heading > 0);
    if (al) { const tag = heading ? `h${heading}` : "p"; out += `<${tag} align="${al}">${line}</${tag}>`; }
    else {
      out += r.kind === "none" ? (heading ? "#".repeat(heading) + " " : "")
        : r.kind === "bullet" ? "  ".repeat(level) + "- "
        : r.kind === "number" ? "   ".repeat(level) + `${numbers[level]}. `
        : "  ".repeat(level) + (r.checked ? "- [x] " : "- [ ] ");
      out += line;
    }
    // plain lines run together in Markdown: a hard break, unless a blank line or a list item follows
    if (r.kind === "none" && !heading && !al && pi < recs.length - 1 && nextKind === kindHere) {
      const next = recs[pi + 1];
      if (!empty(next) && (next.divider || next.kind === "none")) out += "  ";
    }
    if (kindHere && nextKind !== kindHere && pi < recs.length - 1) out += "\n";
  });
  return out;
}

/** A paragraph's text nodes as Markdown: runs of one look each, their markers hugging the words (the app's inlineMarkdown). */
function inlineMarkdown(nodes, escapeStart, inHeading) {
  const runs = [];
  for (const n of nodes) {
    if (n.type !== "text" || !n.text) continue;
    const look = lookOf(n.marks || [], inHeading);
    const key = JSON.stringify(look);
    const last = runs[runs.length - 1];
    if (last && last.key === key) last.text += n.text; else runs.push({ text: n.text, look, key });
  }
  let out = "";
  runs.forEach((r, idx) => {
    const L = r.look;
    let run = L.code ? r.text.replace(/`/g, "'") : escape(r.text, escapeStart && idx === 0);
    const lead = run.match(/^ */)[0], trail = run.match(/ *$/)[0];
    run = run.replace(/^ +| +$/g, "");
    if (run) {
      if (L.code) run = "`" + run + "`";
      if (L.italic) run = `*${run}*`;
      if (L.bold) run = `**${run}**`;
      if (L.strike) run = `~~${run}~~`;
      if (L.underline) run = `<u>${run}</u>`;
      if (L.mark) run = L.mark === DEFAULT_MARK ? `<mark>${run}</mark>` : `<mark style="background:${L.mark}">${run}</mark>`;
      const style = [L.color && `color:${L.color}`, L.size && `font-size:${L.size}em`].filter(Boolean).join(";");
      if (style) run = `<span style="${style}">${run}</span>`;
    }
    out += lead + run + (run ? trail : "");
  });
  return out;
}

function lookOf(marks, inHeading) {
  const has = (t) => marks.some((m) => m.type === t);
  const style = marks.find((m) => m.type === "textStyle")?.attrs || {};
  const hl = marks.find((m) => m.type === "highlight");
  // only the editor's own sizes (em); anything else (a px or pt that came with pasted text) isn't one of mi.'s
  const size = /^[0-9.]+em$/.test(style.fontSize || "") ? clampSize(parseFloat(style.fontSize)) : NaN;
  return {
    bold: has("bold") && !inHeading, italic: has("italic"), strike: has("strike"), underline: has("underline"), code: has("code"),
    mark: hl ? hex(hl.attrs?.color) || DEFAULT_MARK : null,
    color: hex(style.color),
    size: !inHeading && size && Math.abs(size - 1) > 0.001 ? +(Math.round(size * 1000) / 1000) : null,
  };
}

/** A colour as "#RRGGBB" (the editor may hold "rgb(…)"), or null. */
function hex(c) {
  if (!c) return null;
  if (/^#[0-9a-f]{6}$/i.test(c)) return c.toUpperCase();
  const m = /rgba?\((\d+),\s*(\d+),\s*(\d+)/.exec(c);
  return m ? "#" + [m[1], m[2], m[3]].map((v) => (+v).toString(16).padStart(2, "0")).join("").toUpperCase() : null;
}

function escape(s, atLineStart) {
  let b = s.replace(/[\\*_~`<[]/g, (c) => "\\" + c);
  if (atLineStart && MARKDOWN_START.test(b)) b = "\\" + b;
  return b;
}
