// mi. Notes' Markdown through the web editor and back: every sample comes back exactly (the app's MarkdownFixturesTest
// checks the same samples the same way, so the two can't drift apart). Run: node --test web/test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { parse, serialize } from "../src/mimd.js";

const dir = new URL("./fixtures/", import.meta.url);
for (const f of readdirSync(dir).filter((f) => f.endsWith(".md"))) {
  test(`${f} comes back exactly`, () => {
    const md = readFileSync(new URL(f, dir), "utf8");
    assert.equal(serialize(parse(md, "Untitled").doc), md);
  });
}

test("a styled line becomes the editor's marks", () => {
  const { doc } = parse('# T\n\nA <span style="color:#0090FF;font-size:1.5em">big blue</span> <mark style="background:#69DB7C">green</mark>');
  const p = doc.content[1];
  assert.equal(p.type, "paragraph");
  assert.deepEqual(p.content[1].marks, [{ type: "textStyle", attrs: { color: "#0090FF", fontSize: "1.5em" } }]);
  assert.deepEqual(p.content[3].marks, [{ type: "highlight", attrs: { color: "#69DB7C" } }]);
});

test("lists nest, and a checklist keeps its ticks", () => {
  const { doc } = parse("# T\n\n- [ ] a\n  - [x] b");
  const list = doc.content[1];
  assert.equal(list.type, "taskList");
  assert.equal(list.content[0].content[1].type, "taskList");
  assert.equal(list.content[0].content[1].content[0].attrs.checked, true);
});

test("the title is the first line, or the file's name, or none for Untitled", () => {
  assert.equal(parse("# Groceries\n\nmilk").title, "Groceries");
  assert.equal(parse("milk", "Shopping").title, "Shopping");
  assert.equal(parse("milk", "Untitled 2").title, "");
});

test("sizes stay inside the size box, and a pasted px or pt size isn't kept", () => {
  assert.match(serialize(parse('# T\n\n<span style="font-size:11em">huge</span>').doc), /font-size:4em/);
  const pasted = { type: "doc", content: [{ type: "title", content: [{ type: "text", text: "T" }] },
    { type: "paragraph", content: [{ type: "text", text: "x", marks: [{ type: "textStyle", attrs: { fontSize: "11pt" } }] }] }] };
  assert.equal(serialize(pasted), "# T\n\nx");
});
