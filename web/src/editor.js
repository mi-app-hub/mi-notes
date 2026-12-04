// mi. Notes on the Web: the note editor, as the app's. TipTap (ProseMirror), built into vendor/editor.js by `npm run
// build` so the page loads nothing from anyone else's servers. A note is its title line (plain, as the app keeps it)
// then its text, with the formatting the app's Aa and + panels make, and nothing the app's Markdown couldn't carry
// back (mimd.js): no links, no line breaks inside a paragraph, no headings inside lists.
import { Editor, Node, Extension, mergeAttributes } from "@tiptap/core";
import { Plugin } from "@tiptap/pm/state";
import { Decoration, DecorationSet } from "@tiptap/pm/view";
import StarterKit from "@tiptap/starter-kit";
import { TaskList, TaskItem } from "@tiptap/extension-list";
import { TextStyle, Color, FontSize } from "@tiptap/extension-text-style";
import Highlight from "@tiptap/extension-highlight";
import TextAlign from "@tiptap/extension-text-align";
import { Placeholder } from "@tiptap/extensions";
import { parse, serialize } from "./mimd.js";

export { parse, serialize, attachmentsIn, isPdf, cleanName } from "./mimd.js";

/** The note's first line: its title, plain text (as the app's title line), Enter moving on to the text below. */
const Title = Node.create({
  name: "title",
  content: "text*",
  marks: "",
  defining: true,
  parseHTML: () => [{ tag: "h1.title" }],
  renderHTML: ({ HTMLAttributes }) => ["h1", mergeAttributes(HTMLAttributes, { class: "title" }), 0],
  addKeyboardShortcuts() {
    return {
      Enter: ({ editor }) => {
        const { $from } = editor.state.selection;
        if ($from.parent.type.name !== "title") return false;
        const after = editor.state.doc.firstChild.nodeSize;
        return editor.chain().insertContentAt(after, { type: "paragraph" }).setTextSelection(after + 1).run();
      },
    };
  },
});

/** A callout (the + panel's): text set apart in a tinted box, as the app's. */
const Callout = Node.create({
  name: "callout",
  group: "block",
  content: "block+",
  defining: true,
  parseHTML: () => [{ tag: "div[data-callout]" }],
  renderHTML: ({ HTMLAttributes }) => ["div", mergeAttributes(HTMLAttributes, { "data-callout": "", class: "callout" }), 0],
  addCommands() {
    return { toggleCallout: () => ({ commands, editor }) => (editor.isActive("callout") ? commands.lift("callout") : commands.wrapIn("callout")) };
  },
});

/** #tags shown in the accent, as the app's (decorations only: nothing about them is saved but the text). */
const TAG = /(?<![\p{L}\p{N}_#/&\\])#((?=[\p{L}\p{N}_/-]*[\p{L}_/-])[\p{L}\p{N}_/-]+)/gu;
const Tags = Extension.create({
  name: "tags",
  addProseMirrorPlugins() {
    const find = (doc) => {
      const out = [];
      doc.descendants((node, pos) => {
        if (!node.isText) return;
        for (const m of node.text.matchAll(TAG)) out.push(Decoration.inline(pos + m.index, pos + m.index + m[0].length, { class: "tag" }));
      });
      return DecorationSet.create(doc, out);
    };
    return [new Plugin({ state: { init: (_, { doc }) => find(doc), apply: (tr, old) => (tr.docChanged ? find(tr.doc) : old) }, props: { decorations(state) { return this.getState(state); } } })];
  },
});

/**
 * A picture or PDF in the text, on a line of its own (as the app's): the picture itself (fetched from Drive, [url]), or
 * a PDF's tile. A click opens it ([open]); its ✕ takes it out.
 */
const Attachment = Node.create({
  name: "attachment",
  group: "block",
  atom: true,
  selectable: true,
  addOptions: () => ({ url: async () => null, open: () => {} }),
  addAttributes: () => ({ file: { default: "" }, name: { default: "" } }),
  parseHTML: () => [{ tag: "div[data-attachment]", getAttrs: (el) => ({ file: el.getAttribute("data-attachment"), name: el.getAttribute("data-name") || "" }) }],
  renderHTML: ({ node }) => ["div", { "data-attachment": node.attrs.file, "data-name": node.attrs.name, class: "attachment" }],
  addNodeView() {
    const { url, open } = this.options;
    return ({ node, getPos, editor }) => {
      const dom = document.createElement("div");
      const pdf = /\.pdf$/i.test(node.attrs.file);
      dom.className = `attachment ${pdf ? "pdf" : "pic"}`;
      dom.contentEditable = "false";
      dom.title = node.attrs.name;
      if (pdf) dom.innerHTML = `<span class="badge">PDF</span><span class="att-name"></span>`, (dom.querySelector(".att-name").textContent = node.attrs.name || "Document.pdf");
      else url(node.attrs.file).then((u) => { if (u) { const img = new Image(); img.src = u; img.alt = node.attrs.name; dom.append(img); dom.classList.add("loaded"); } });
      const x = document.createElement("button");
      x.className = "att-remove"; x.type = "button"; x.title = "Remove"; x.setAttribute("aria-label", `Remove ${node.attrs.name}`); x.textContent = "✕";
      x.onmousedown = (e) => e.preventDefault();
      x.onclick = (e) => { e.stopPropagation(); const at = getPos(); editor.chain().focus().deleteRange({ from: at, to: at + node.nodeSize }).run(); };
      dom.append(x);
      dom.onclick = () => open({ ...node.attrs });
      return { dom, ignoreMutation: () => true };
    };
  },
});

/**
 * Text pasted from another page or document without its colour, size and background: they're that page's (black text on
 * white, 11 pt), not the note's, and would be unreadable in dark mode or far too big. Copying inside the editor keeps them
 * (ProseMirror marks its own copies with data-pm-slice).
 */
function plainStyles(html) {
  if (html.includes("data-pm-slice")) return html;
  const doc = new DOMParser().parseFromString(html, "text/html");
  doc.querySelectorAll("[style]").forEach((el) => {
    ["color", "font-size", "background", "background-color"].forEach((p) => el.style.removeProperty(p));
  });
  doc.querySelectorAll("font[color], font[size]").forEach((el) => { el.removeAttribute("color"); el.removeAttribute("size"); });
  return doc.body.innerHTML;
}

/**
 * An editor in [element] for a note's Markdown [md] ([fallbackTitle]: its file's name, for a note without a "# " line).
 * [attachmentUrl]: a URL to show a picture by its file (or null); [openAttachment]: one clicked.
 * [onChange] gets the note's Markdown after every change; [onState] fires whenever the formatting at the cursor may
 * have changed (to light up the panels' buttons).
 */
export function createEditor(element, { md, fallbackTitle, onChange, onState, attachmentUrl, openAttachment }) {
  const editor = new Editor({
    element,
    extensions: [
      StarterKit.configure({ document: false, heading: { levels: [1, 2, 3] }, hardBreak: false, link: false }),
      Node.create({ name: "doc", topNode: true, content: "title block+" }),
      Title,
      Callout,
      Tags,
      Attachment.configure({ url: attachmentUrl || (async () => null), open: openAttachment || (() => {}) }),
      TaskList,
      TaskItem.configure({ nested: true }),
      TextStyle,
      Color,
      FontSize,
      // highlights see-through over the text, as the app's (its colour at about 45%)
      Highlight.extend({
        addAttributes() {
          return { color: { default: null, parseHTML: (el) => el.getAttribute("data-color"), renderHTML: (a) => (a.color ? { "data-color": a.color, style: `background-color:${a.color}73` } : {}) } };
        },
      }).configure({ multicolor: true }),
      TextAlign.configure({ types: ["heading", "paragraph"] }),
      Placeholder.configure({
        includeChildren: false,
        placeholder: ({ node, editor: ed }) => {
          if (node.type.name === "title") return "Title";
          const doc = ed.state.doc;
          return doc.childCount === 2 && doc.child(1) === node && node.type.name === "paragraph" ? "Start writing" : "";
        },
      }),
    ],
    content: parse(md, fallbackTitle).doc,
    editorProps: { transformPastedHTML: plainStyles },
    onUpdate: ({ editor: ed }) => { onChange?.(serialize(ed.getJSON())); onState?.(); },
    onSelectionUpdate: () => onState?.(),
    onTransaction: () => onState?.(),
  });
  return editor;
}

/** The text size at the cursor, in points (17 is the page's own size, as the app's size box). */
export const BASE_PT = 17;
export const SIZES = [...Array.from({ length: 10 }, (_, i) => 9 + i), 20, 22, 24, 28, 32, 36, 40, 48, 56, 64, 68];
export function sizeAt(editor) {
  const fs = editor.getAttributes("textStyle").fontSize;
  return fs ? Math.round(parseFloat(fs) * BASE_PT) : BASE_PT;
}
export function setSize(editor, pt) {
  const p = Math.max(9, Math.min(68, pt));
  const c = editor.chain().focus();
  (p === BASE_PT ? c.unsetFontSize() : c.setFontSize(`${+(p / BASE_PT).toFixed(3)}em`)).run();
}
