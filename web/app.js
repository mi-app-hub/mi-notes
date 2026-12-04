// mi. Notes on the Web: your synced notes (mi/notes in mi.'s hidden folder in your Google Drive, Drive's app data folder,
// which only mi.'s apps can see), read and saved straight between this page and Google Drive. Same layout and
// appProperties as the app (sync/SyncRules.kt): mi/notes/<Folder>/<Title>.md, each file tagged miApp=notes and
// miNote=<the note's id>; folders tagged miFolder=<the folder's id>. The phone brings changes made here in at its next
// sync (and keeps both versions when a note changed in both places).
//
// Like the app, nothing is written while you type: a note is saved, and the list synced with Drive, when you close it;
// making or deleting a note or a folder syncs straight away.
// the sign-in client lives in config.js, which isn't in git (config.example.js): without it, the page says it isn't set up
const { CLIENT_ID } = await import("./config.js").catch(() => ({ CLIENT_ID: "" }));
import { ICONS } from "./icons.js";
import { createEditor, sizeAt, setSize, SIZES, attachmentsIn, isPdf, cleanName } from "./vendor/editor.js";

const SCOPE = "https://www.googleapis.com/auth/drive.appdata";
const HIDDEN = "appDataFolder";
const API = "https://www.googleapis.com/drive/v3";
const UPLOAD = "https://www.googleapis.com/upload/drive/v3";
const FOLDER = "application/vnd.google-apps.folder";
const FIELDS = "id,name,parents,md5Checksum,trashed,mimeType,appProperties,modifiedTime";
const $ = (id) => document.getElementById(id);

let token = null, tokenClient = null;
let root = null;            // the Drive folder mi/notes
let items = [];             // every live file and folder of mi. Notes'
const texts = new Map();    // a note's text, by file id: { md5, text } (fetched again only when its file changes)
let place = null;           // the folder shown (a Drive folder id), null: All Notes
let lastSync = 0, syncing = false;
let view = localStorage.getItem("mi-notes-view") === "grid" ? "grid" : "list"; // the notes as a list or a grid (this browser)

// ---------------------------------------------------------------- icons, notices, menus, questions

document.querySelectorAll("[data-icon]").forEach((b) => (b.innerHTML = svg(b.dataset.icon)));
function svg(name) { return `<svg class="sym" viewBox="0 0 960 960" aria-hidden="true"><path d="${ICONS[name] || ""}"/></svg>`; }
function esc(s) { return String(s).replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c])); }

let noticeTimer = null;
function notice(text, action, onAction) {
  $("notice-text").textContent = text;
  const b = $("notice-action");
  b.hidden = !action; b.textContent = action || ""; b.onclick = () => { $("notice").hidden = true; onAction && onAction(); };
  $("notice").hidden = false;
  clearTimeout(noticeTimer); noticeTimer = setTimeout(() => ($("notice").hidden = true), action ? 5000 : 2500);
}

/** A menu by [anchor] (below it, or above when there's no room); [onPick] gets the button chosen. */
function showMenu(anchor, html, onPick) {
  const m = $("menu");
  m.innerHTML = html; m.hidden = false; $("scrim").hidden = false;
  const r = anchor.getBoundingClientRect(), w = m.offsetWidth, h = m.offsetHeight;
  m.style.left = Math.min(Math.max(8, r.right - w), innerWidth - w - 8) + "px";
  m.style.top = (r.bottom + 4 + h > innerHeight ? Math.max(8, r.top - h - 4) : r.bottom + 4) + "px";
  m.onclick = (e) => { const b = e.target.closest("button"); if (!b) return; closeMenus(); onPick(b); };
}
function closeMenus() { $("menu").hidden = true; $("scrim").hidden = true; }
$("scrim").onclick = closeMenus;
document.addEventListener("keydown", (e) => { if (e.key === "Escape") closeMenus(); });

/** Asks for a name in a small dialog; null when cancelled. */
function ask(title, value = "", action = "Create") {
  return new Promise((done) => {
    // (the action comes first, so Enter does it; the CSS shows it last)
    const d = document.createElement("dialog");
    d.className = "dialog";
    d.innerHTML = `<form method="dialog"><h2>${esc(title)}</h2><input name="v" value="${esc(value)}" autocomplete="off" required>
      <div class="actions"><button value="ok" class="text-btn strong">${esc(action)}</button><button value="" formnovalidate class="text-btn">Cancel</button></div></form>`;
    document.body.append(d);
    d.showModal();
    const input = d.querySelector("input");
    input.select();
    d.onclose = () => { done(d.returnValue === "ok" ? input.value.trim() || null : null); d.remove(); };
  });
}

// ---------------------------------------------------------------- signing in

// Google gives a browser an access token for an hour, and no way to renew it without a server (mi. has none). It's kept
// for this tab only (sessionStorage: gone when the tab closes), so a refresh doesn't sign you out; after that, having
// signed in before makes signing in again one click, with no account to choose.
const KEPT = "mi-notes-token", BEFORE = "mi-notes-signed-in";

function start() {
  if (!CLIENT_ID) { $("welcome").hidden = false; $("setup").hidden = false; $("signin").disabled = true; return; }
  $("signin").onclick = signIn;
  try {
    const kept = JSON.parse(sessionStorage.getItem(KEPT) || "null");
    if (kept && kept.until > Date.now() + 60_000) { token = kept.token; $("home").hidden = false; sync(); return; }
  } catch {}
  sessionStorage.removeItem(KEPT);
  if (localStorage.getItem(BEFORE)) $("signin").textContent = "Continue with Google";
  $("welcome").hidden = false;
}
function signIn() {
  if (!window.google?.accounts?.oauth2) { notice("Couldn't reach Google. Check your connection"); return; }
  tokenClient ??= google.accounts.oauth2.initTokenClient({
    client_id: CLIENT_ID, scope: SCOPE,
    callback: async (r) => {
      if (r.error || !r.access_token) { notice("Couldn't sign in to Google"); return; }
      token = r.access_token;
      sessionStorage.setItem(KEPT, JSON.stringify({ token, until: Date.now() + (r.expires_in || 3600) * 1000 }));
      localStorage.setItem(BEFORE, "1");
      $("welcome").hidden = true;
      if (!open) $("home").hidden = false;
      await sync();
    },
  });
  tokenClient.requestAccessToken({ prompt: token || localStorage.getItem(BEFORE) ? "" : "select_account" });
}
$("signout").onclick = () => {
  if (token) google.accounts.oauth2.revoke(token, () => {});
  token = null; items = []; root = null; texts.clear();
  sessionStorage.removeItem(KEPT); localStorage.removeItem(BEFORE);
  $("signin").textContent = "Sign in with Google";
  $("home").hidden = true; $("welcome").hidden = false;
};

// ---------------------------------------------------------------- Google Drive

async function api(method, url, body, type) {
  const r = await fetch(url, { method, headers: { Authorization: "Bearer " + token, ...(type ? { "Content-Type": type } : {}) }, body });
  if (r.status === 401) { const e = new Error("signed out"); e.code = 401; throw e; }
  if (!r.ok) { const e = new Error(await r.text()); e.code = r.status; throw e; }
  return url.includes("alt=media") ? r.text() : r.json();
}
const has = (k, v) => `appProperties has { key='${k}' and value='${String(v).replace(/'/g, "\\'")}' }`;
async function list(q) {
  const out = []; let page = "";
  do {
    const r = await api("GET", `${API}/files?spaces=${HIDDEN}&pageSize=1000&fields=${encodeURIComponent(`nextPageToken,files(${FIELDS})`)}&q=${encodeURIComponent(q)}${page ? "&pageToken=" + page : ""}`);
    out.push(...r.files); page = r.nextPageToken || "";
  } while (page);
  return out;
}
function create(name, parent, props, content) {
  const meta = { name, parents: [parent], appProperties: props, mimeType: content == null ? FOLDER : "text/markdown" };
  if (content == null) return api("POST", `${API}/files?fields=${FIELDS}`, JSON.stringify(meta), "application/json");
  return multipart("POST", `${UPLOAD}/files?uploadType=multipart&fields=${FIELDS}`, meta, content);
}
function update(id, meta, { content, from, to } = {}) {
  const move = to && to !== from ? `&addParents=${to}${from ? "&removeParents=" + from : ""}` : "";
  if (content == null) return api("PATCH", `${API}/files/${id}?fields=${FIELDS}${move}`, JSON.stringify(meta), "application/json");
  return multipart("PATCH", `${UPLOAD}/files/${id}?uploadType=multipart&fields=${FIELDS}${move}`, meta, content);
}
function multipart(method, url, meta, content) {
  const b = "mi-notes-" + Date.now();
  const body = `--${b}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${JSON.stringify(meta)}\r\n--${b}\r\nContent-Type: text/markdown; charset=UTF-8\r\n\r\n${content}\r\n--${b}--`;
  return api(method, url, body, `multipart/related; boundary=${b}`);
}

/** mi/notes in the hidden folder, found by its appProperties (as the app does), else made. */
async function findRoot() {
  const found = await list(`${has("miRole", "root")} and ${has("miApp", "notes")} and trashed = false`);
  if (found.length) return found[0].id;
  const fam = (await list(`${has("miRole", "family")} and trashed = false`))[0] || (await create("mi", HIDDEN, { miRole: "family" }));
  return (await create("notes", fam.id, { miApp: "notes", miRole: "root" })).id;
}

/** Brings the list in step with Google Drive, then the text of every note that changed (for previews and search). */
let syncRun = 0; // two syncs at once (Delete, then Undo straight away): only the latest one's list is used
async function sync() {
  if (!token) return;
  const run = ++syncRun;
  syncing = true; syncLine();
  try {
    root ??= await findRoot();
    const found = (await list(`${has("miApp", "notes")} and trashed = false`)).filter((f) => f.id !== root);
    if (run !== syncRun) return;
    items = found;
    lastSync = Date.now();
  } catch (e) { if (run === syncRun) failed(e); }
  if (run !== syncRun) return;
  syncing = false; syncLine(); render();
  loadTexts();
}
$("syncbtn").onclick = sync;
// back on this tab: catch up with what the phone changed meanwhile (reading only; nothing is written)
document.addEventListener("visibilitychange", () => { if (!document.hidden && token && !open && !syncing) sync(); });

const textOf = (f) => { const t = texts.get(f.id); return t && t.md5 === f.md5Checksum ? t.text : null; };
const remember = (f, text) => texts.set(f.id, { md5: f.md5Checksum, text });

async function loadTexts() {
  const todo = notes().filter((f) => textOf(f) == null);
  let next = 0, timer = null;
  const worker = async () => {
    while (next < todo.length) {
      const f = todo[next++];
      try { remember(f, await api("GET", `${API}/files/${f.id}?alt=media`)); } catch { remember(f, ""); }
      clearTimeout(timer); timer = setTimeout(render, 150);
    }
  };
  await Promise.all(Array.from({ length: 6 }, worker));
}

function failed(e) {
  if (e.code === 401) { token = null; sessionStorage.removeItem(KEPT); notice("Sign in again to keep going", "Sign In", signIn); return; }
  console.warn(e); notice(e.code ? "Google Drive said no. Try again" : "Couldn't reach Google Drive");
}

function syncLine() {
  $("synced").textContent = syncing ? "Syncing…" : lastSync ? `Synced ${new Date(lastSync).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}` : "Sync";
  $("syncbtn").classList.toggle("turning", syncing);
}

// ---------------------------------------------------------------- your notes

const folders = () => items.filter((f) => f.mimeType === FOLDER && f.appProperties?.miFolder && (f.parents || [])[0] === root).sort((a, b) => a.name.localeCompare(b.name));
const notes = () => items.filter((f) => f.mimeType !== FOLDER && f.appProperties?.miNote);
const parentOf = (f) => (f.parents || [])[0] || root;
const folderName = (id) => folders().find((d) => d.id === id)?.name;
const pinned = (f) => f.appProperties?.miPinned === "true";
/** A note's reminder still to ring, as "Tomorrow 9:00 AM" (set on the phone, which rings it; "<ms>|<repeat>" in appProperties). */
function reminderOf(f) {
  const [at, repeat] = (f?.appProperties?.miRemind || "").split("|");
  let t = +at;
  if (!t) return "";
  const steps = { daily: (d) => d.setDate(d.getDate() + 1), weekly: (d) => d.setDate(d.getDate() + 7), monthly: (d) => d.setMonth(d.getMonth() + 1), yearly: (d) => d.setFullYear(d.getFullYear() + 1) };
  if (t < Date.now()) {
    if (!steps[repeat]) return "";
    const d = new Date(t);
    for (let i = 0; i < 5000 && d.getTime() < Date.now(); i++) steps[repeat](d);
    t = d.getTime();
  }
  const d = new Date(t), today = new Date(), tomorrow = new Date(); tomorrow.setDate(today.getDate() + 1);
  const time = d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
  if (d.toDateString() === today.toDateString()) return `Today ${time}`;
  if (d.toDateString() === tomorrow.toDateString()) return `Tomorrow ${time}`;
  return d.toLocaleDateString([], { weekday: "short", month: "short", day: "numeric" }) + `, ${time}`;
}
const bell = (f) => { const r = reminderOf(f); return r ? `<span class="remind" title="Reminder">${svg("notifications")}${esc(r)}</span>` : ""; };
const COLORS = { red: "#FF6B6B", orange: "#FFA94D", yellow: "#FFD43B", green: "#69DB7C", teal: "#38D9A9", blue: "#4DABF7", purple: "#B197FC", pink: "#F783AC", gray: "#ADB5BD" };
const titleFrom = (md) => { const first = md.replace(/^\n+/, "").split("\n")[0]; return first.startsWith("# ") ? first.slice(2).trim() : ""; };
/** A note's title: its first line when it's a "# " heading (once its text is in), else its file's name; "" for Untitled. */
function titleOf(f) {
  const t = textOf(f);
  if (t != null) return titleFrom(t);
  const n = f.name.replace(/\.md$/, "");
  return /^Untitled( \(\d+\))?$/.test(n) ? "" : n;
}

// a #tag, as the app's (NotesRules.TAG): # then a letter, then letters, digits, _ or -; not inside a word or an address
const TAG = /(?<![\p{L}\p{N}_#/&\\])#((?=[\p{L}\p{N}_/-]*[\p{L}_/-])[\p{L}\p{N}_/-]+)/gu;
// (read from the note's words, not its Markdown's tags: a colour's "#0090FF" in <span style> isn't a tag)
const tagsOf = (f) => new Set([...`${titleOf(f)}\n${(textOf(f) || "").replace(/<[^>]+>/g, " ")}`.matchAll(TAG)].map((m) => m[1].toLowerCase()));
let tagFilter = new Set(); // the tags chosen in the side bar: a note shows when it has all of them

function shown() {
  const q = $("search").value.trim().toLowerCase();
  return notes()
    .filter((f) => !place || parentOf(f) === place)
    .filter((f) => !tagFilter.size || [...tagFilter].every((t) => tagsOf(f).has(t)))
    .filter((f) => !q || titleOf(f).toLowerCase().includes(q) || (textOf(f) || "").toLowerCase().includes(q))
    .sort((a, b) => (pinned(b) - pinned(a)) || b.modifiedTime.localeCompare(a.modifiedTime));
}

function render() {
  const fs = folders();
  if (place && !fs.some((f) => f.id === place)) place = null;
  const q = $("search").value.trim();
  $("place").textContent = place ? folderName(place) : "All Notes";
  const rows = shown();
  $("count").textContent = (rows.length === 1 ? "1 note" : `${rows.length} notes`) + (q ? ` matching “${q}”` : "");

  const count = (id) => notes().filter((f) => !id || parentOf(f) === id).length;
  const folderRow = (id, name, icon) => `<div class="folder ${(id || null) === place ? "on" : ""}">
      <button class="folder-open" data-f="${id}">${svg(icon)}<span class="name">${esc(name)}</span><small>${count(id || null)}</small></button>
      ${id ? `<button class="folder-more" data-fm="${id}" aria-label="${esc(name)} options" title="Folder options">${svg("more_vert")}</button>` : ""}</div>`;
  // every tag in use, the most used first
  const counts = new Map();
  for (const n of notes()) for (const t of tagsOf(n)) counts.set(t, (counts.get(t) || 0) + 1);
  for (const t of tagFilter) if (!counts.has(t)) tagFilter.delete(t);
  const tags = [...counts].sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
  $("folders").innerHTML = folderRow("", "All Notes", "edit") + fs.map((f) => folderRow(f.id, f.name, "folder")).join("") +
    `<button class="folder-new" id="newfolder">${svg("create_new_folder")}New Folder</button>` +
    (tags.length ? `<div class="side-label">Tags</div>` + tags.map(([t, n]) => `<div class="folder ${tagFilter.has(t) ? "on" : ""}">
      <button class="folder-open" data-tag="${esc(t)}">${svg("tag")}<span class="name">${esc(t)}</span><small>${n}</small></button></div>`).join("") : "");
  $("folders").querySelectorAll("[data-tag]").forEach((b) => (b.onclick = () => { const t = b.dataset.tag; tagFilter.has(t) ? tagFilter.delete(t) : tagFilter.add(t); render(); }));
  $("folders").querySelectorAll("[data-f]").forEach((b) => (b.onclick = () => { place = b.dataset.f || null; render(); }));
  $("folders").querySelectorAll("[data-fm]").forEach((b) => (b.onclick = () => folderMenu(b, b.dataset.fm)));
  $("newfolder").onclick = newFolder;

  document.querySelectorAll("[data-view]").forEach((b) => b.classList.toggle("on", b.dataset.view === view));
  $("list").className = view;
  $("list").innerHTML = rows.length
    ? rows.map((f) => {
        const c = COLORS[f.appProperties?.miColor], title = titleOf(f), text = textOf(f);
        const tint = c ? `tinted" style="--note:${c}` : "";
        const where = !place && folderName(parentOf(f)) ? esc(folderName(parentOf(f))) : "";
        const pin = pinned(f) ? `<span class="pin" title="Pinned">${svg("keep")}</span>` : "";
        const more = `<button class="doc-more" data-more="${f.id}" aria-label="Note options" title="Note options">${svg("more_vert")}</button>`;
        const atts = text ? attachmentsIn(text) : [];
        const clip = atts.length ? `<span class="clip" title="${atts.length === 1 ? "1 attachment" : atts.length + " attachments"}">${svg("attach_file")}${atts.length > 1 ? atts.length : ""}</span>` : "";
        if (view === "grid") return `<div class="card ${tint}" data-id="${f.id}">
          <button class="card-open" data-open="${f.id}">
            ${atts.length ? `<span class="card-pic" data-att="${esc(atts[0].file)}" data-pdf="${isPdf(atts[0]) ? 1 : ""}">${svg(isPdf(atts[0]) ? "picture_as_pdf" : "image")}</span>` : ""}
            ${title ? `<span class="card-title">${esc(title)}</span>` : ""}
            ${text ? `<span class="card-text">${esc(preview(text, !title, "\n"))}</span>` : ""}
            ${bell(f)}<span class="card-foot"><b>${when(f.modifiedTime)}</b>${where ? " · " + where : ""}${clip}${pin}</span>
          </button>${more}</div>`;
        return `<div class="doc ${tint}" data-id="${f.id}">
          <button class="doc-open" data-open="${f.id}">
            <span class="doc-main"><span class="doc-title ${title ? "" : "untitled"}">${esc(title || "Untitled")}</span>
              <span class="doc-snip">${bell(f)}${text ? esc(preview(text, !title)) : ""}</span></span>
            ${clip}${pin}<span class="doc-folder">${where}</span><span class="doc-when">${when(f.modifiedTime)}</span>
          </button>${more}</div>`;
      }).join("")
    : `<div class="empty-state">${svg(q ? "search" : "edit")}${q ? "No Matches" : "No Notes Yet"}</div>`;
  $("list").querySelectorAll("[data-open]").forEach((b) => (b.onclick = () => openNote(byId(b.dataset.open))));
  $("list").querySelectorAll("[data-more]").forEach((b) => (b.onclick = () => noteMenu(b, byId(b.dataset.more))));
  $("list").querySelectorAll("[data-id]").forEach((r) => (r.oncontextmenu = (e) => { e.preventDefault(); noteMenu(r.querySelector(".doc-more"), byId(r.dataset.id)); }));
  // each card's first picture, fetched once (a PDF keeps its symbol)
  $("list").querySelectorAll(".card-pic[data-att]").forEach(async (el) => {
    if (el.dataset.pdf) return;
    const url = await attachmentUrl(el.dataset.att);
    if (url && el.isConnected) el.innerHTML = `<img src="${url}" alt="">`;
  });
}
document.querySelectorAll("[data-view]").forEach((b) => (b.onclick = () => { view = b.dataset.view; localStorage.setItem("mi-notes-view", view); render(); }));
const byId = (id) => items.find((f) => f.id === id);

/** A note's preview: its text without its title and Markdown's marks, its lines joined by [sep] (one line in the list). */
function preview(md, untitled, sep = "  ·  ") {
  let lines = md.replace(/\r\n/g, "\n").split("\n");
  if (!untitled && lines[0]?.startsWith("# ")) lines = lines.slice(1);
  return lines.filter((l) => l.trim() && !/^(```|---\s*$|> \[!|!?\[[^\]]*]\(attachments\/)/.test(l))
    .map((l) => l.trim().replace(/^- \[ \] /, "☐ ").replace(/^- \[[xX]\] /, "☑ ").replace(/^[-+*] /, "").replace(/^#{1,3} |^> ?/, "")
      .replace(/<[^>]+>/g, "").replace(/\*\*|~~|`/g, "").replace(/(^|[^\\])\*/g, "$1").replace(/\\(.)/g, "$1"))
    .slice(0, sep === "\n" ? (untitled ? 10 : 8) : 6).join(sep);
}

function when(iso) {
  const d = new Date(iso), now = new Date();
  if (d.toDateString() === now.toDateString()) return d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
  const y = new Date(now); y.setDate(now.getDate() - 1);
  if (d.toDateString() === y.toDateString()) return "Yesterday";
  if ((now - d) / 864e5 < 7) return d.toLocaleDateString([], { weekday: "long" });
  return d.toLocaleDateString([], { month: "short", day: "numeric", ...(d.getFullYear() !== now.getFullYear() ? { year: "numeric" } : {}) });
}

$("search").oninput = render;
$("search").onkeydown = (e) => { if (e.key === "Escape") { $("search").value = ""; render(); } };

// ---------------------------------------------------------------- notes: pin, move, delete (from the list or the open note)

function props(pin = false, color = "none") { return { miApp: "notes", miNote: crypto.randomUUID(), miPinned: String(pin), miColor: color, miCreated: String(Date.now()) }; }
const colorOf = (f) => (COLORS[f.appProperties?.miColor] ? f.appProperties.miColor : "none");

/**
 * [f] as Drive has it now (the phone may have changed it since the list was read), so a change made here starts from
 * there and doesn't put back an older folder, pin or colour. False (and a sync) when it was deleted somewhere else.
 */
async function fresh(f) {
  Object.assign(f, await api("GET", `${API}/files/${f.id}?fields=${FIELDS}`));
  if (!f.trashed) return true;
  notice("This note was deleted somewhere else");
  sync();
  return false;
}

/** A file name for [title] in [parent] that no other note there has (the app's fileNameFor). */
function nameIn(parent, title, self) {
  const base = (title.trim().replace(/[\\/:*?"<>|\n\r\t]/g, " ").replace(/ {2,}/g, " ").trim().slice(0, 100)) || "Untitled";
  if (self && parentOf(self) === parent && (self.name === `${base}.md` || new RegExp(`^${base.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")} \\(\\d+\\)\\.md$`).test(self.name))) return self.name;
  const taken = new Set(notes().filter((f) => f !== self && parentOf(f) === parent).map((f) => f.name));
  if (!taken.has(`${base}.md`)) return `${base}.md`;
  let i = 2; while (taken.has(`${base} (${i}).md`)) i++;
  return `${base} (${i}).md`;
}

/** The note menu for [f] (a file, or null: the open note that isn't saved yet). */
function noteMenu(anchor, f) {
  const isPinned = f ? pinned(f) : open.pinned, here = f ? parentOf(f) : open.parent, color = f ? colorOf(f) : open.color;
  showMenu(anchor,
    `<button data-act="pin">${svg("keep")}${isPinned ? "Unpin" : "Pin"}</button>` +
    `<h3>Color</h3><div class="menu-colors">${["none", ...Object.keys(COLORS)].map((c) => `<button data-color="${c}" class="${c === color ? "on" : ""}" aria-label="${c === "none" ? "Default" : c}" title="${c === "none" ? "Default" : c[0].toUpperCase() + c.slice(1)}" ${c === "none" ? "" : `style="background:${COLORS[c]}"`}>${c === color ? svg("check") : ""}</button>`).join("")}</div>` +
    `<h3>Move to Folder</h3>` +
    [{ id: root, name: "No Folder" }, ...folders()].map((d) => `<button data-move="${d.id}" class="${d.id === here ? "on" : ""}">${svg("folder")}${esc(d.name)}</button>`).join("") +
    `<hr><button data-act="delete" class="danger">${svg("delete")}Delete Note</button>`,
    async (b) => {
      if (!f) { // not in Drive yet: these wait for it to be saved
        if (b.dataset.act === "pin") open.pinned = !open.pinned;
        if (b.dataset.color) { open.color = b.dataset.color; tintPaper(); }
        if (b.dataset.move) open.parent = b.dataset.move;
        if (b.dataset.act === "delete") { trashDetached([]); dirty = false; closeEditor(); render(); }
        else noteBar();
        return;
      }
      try {
        if (b.dataset.act === "delete") return deleteNote(f);
        if (!(await fresh(f))) { if (open?.file === f) { dirty = false; closeEditor(); } return; }
        // only the detail that changed: the others stay as Drive has them
        if (b.dataset.act === "pin") Object.assign(f, await update(f.id, { appProperties: { miPinned: String(!pinned(f)) } }));
        if (b.dataset.color && b.dataset.color !== colorOf(f)) Object.assign(f, await update(f.id, { appProperties: { miColor: b.dataset.color } }));
        if (b.dataset.move && b.dataset.move !== parentOf(f)) {
          const from = parentOf(f);
          Object.assign(f, await update(f.id, { name: nameIn(b.dataset.move, titleOf(f), null) }, { from, to: b.dataset.move }));
          notice(`Moved to ${folderName(b.dataset.move) || "No Folder"}`);
        }
        if (open?.file === f) { open.parent = parentOf(f); open.pinned = pinned(f); open.color = colorOf(f); noteBar(); tintPaper(); }
        render();
      } catch (e) { failed(e); }
    });
}

/** Into Drive's trash (the phone moves it to Recently Deleted), then a sync. Undo brings it back. */
async function deleteNote(f) {
  try {
    await update(f.id, { trashed: true });
    if (open?.file === f) { dirty = false; closeEditor(); }
    items = items.filter((x) => x !== f); render();
    notice("Note deleted", "Undo", async () => { try { await update(f.id, { trashed: false }); } catch (e) { failed(e); } sync(); });
    sync();
  } catch (e) { failed(e); }
}

// ---------------------------------------------------------------- folders

async function newFolder() {
  const name = await ask("New Folder");
  if (!name) return;
  try { const d = await create(name, root, { miApp: "notes", miFolder: crypto.randomUUID() }); items.push(d); place = d.id; render(); sync(); }
  catch (e) { failed(e); }
}

function folderMenu(anchor, id) {
  const d = byId(id);
  showMenu(anchor, `<button data-act="rename">${svg("edit")}Rename</button><button data-act="delete" class="danger">${svg("delete")}Delete Folder</button>`, async (b) => {
    try {
      if (b.dataset.act === "rename") {
        const name = await ask("Rename Folder", d.name, "Rename");
        if (name && name !== d.name) { Object.assign(d, await update(id, { name })); render(); sync(); }
      }
      if (b.dataset.act === "delete") await deleteFolder(d);
    } catch (e) { failed(e); }
  });
}

/** Deletes a folder as the app does: its notes stay, moved out to No Folder. Undo puts it and them back. */
async function deleteFolder(d) {
  // what's in it on Drive now (the phone may have added a note since the list was read): trashing the folder would
  // trash anything left in it
  const inIt = (await list(`'${d.id}' in parents and trashed = false`)).map((f) => { const known = byId(f.id); if (known) return Object.assign(known, f); items.push(f); return f; });
  const move = async (list, from, to) => { for (const n of list) Object.assign(n, await update(n.id, { name: nameIn(to, titleOf(n), null) }, { from, to })); };
  await move(inIt, d.id, root);
  await update(d.id, { trashed: true });
  items = items.filter((f) => f !== d);
  if (place === d.id) place = null;
  render();
  notice(`Folder deleted${inIt.length ? `, its ${inIt.length === 1 ? "note" : "notes"} kept` : ""}`, "Undo", async () => {
    try { await update(d.id, { trashed: false }); items.push(d); await move(inIt, root, d.id); } catch (e) { failed(e); }
    sync();
  });
  sync();
}

// ---------------------------------------------------------------- a note, as a document

let editor = null;          // the open note's editor
let open = null;            // the open note: { file (null until it's saved), parent, pinned, color, text (as saved), md5 }
let pending = "";           // its Markdown now
let dirty = false;          // changed since it was opened or saved
let closing = false;
let panel = null;           // the panel open: "format", "insert" or null
let swatches = null;        // the Aa panel's swatches showing: "color", "highlight" or null

async function openNote(f) {
  if (!f) return;
  try {
    // as Drive has it now: the phone may have changed it since the list was read
    if (!(await fresh(f))) return;
    let text = textOf(f);
    if (text == null) { text = await api("GET", `${API}/files/${f.id}?alt=media`); remember(f, text); }
    openEditor({ file: f, parent: parentOf(f), pinned: pinned(f), color: colorOf(f), text, md5: f.md5Checksum }, f.name.replace(/\.md$/, ""));
  } catch (e) { failed(e); }
}

$("new").onclick = () => {
  openEditor({ file: null, parent: place || root, pinned: false, color: "none", text: "", md5: null }, "");
  editor.commands.focus("start");
};

function openEditor(note, fallbackTitle) {
  open = note; pending = note.text; dirty = false; panel = null; swatches = null;
  open.attachedAt = attachmentsIn(note.text).map((a) => a.file); open.uploaded = [];
  editor?.destroy();
  $("editor").innerHTML = "";
  editor = createEditor($("editor"), {
    md: note.text, fallbackTitle,
    onChange: (md) => { pending = md; const was = dirty; dirty = md !== open.text; if (dirty !== was) noteBar(); else meta(); },
    onState: renderTools,
    attachmentUrl, openAttachment,
  });
  $("home").hidden = true; $("note").hidden = false;
  window.scrollTo(0, 0);
  tintPaper();
  noteBar();
  renderTools();
}

/** The page in the note's colour, as the app's. */
function tintPaper() {
  const c = open && COLORS[open.color];
  $("page").classList.toggle("tinted", !!c);
  $("page").style.setProperty("--note", c || "");
}

// ---- attachments: pictures and PDFs, files in mi/notes/attachments (the app's attach/ and NotesSync)

const urls = new Map(); // an attachment's file → a blob: URL for it, once fetched
const attachmentsFolder = () => items.find((f) => f.mimeType === FOLDER && f.appProperties?.miRole === "attachments" && (f.parents || [])[0] === root);

/** A URL to show attachment [file] (fetched from Drive once), or null when Drive hasn't got it (yet: the phone uploads it at its next sync). */
async function attachmentUrl(file) {
  if (urls.has(file)) return urls.get(file);
  const f = items.find((x) => x.appProperties?.miAttachment === file);
  if (!f) return null;
  try {
    const r = await fetch(`${API}/files/${f.id}?alt=media`, { headers: { Authorization: "Bearer " + token } });
    if (!r.ok) return null;
    const url = URL.createObjectURL(await r.blob());
    urls.set(file, url);
    return url;
  } catch { return null; }
}

/** A picture or PDF in the note clicked: a picture opens large, a PDF in the browser's own viewer. */
async function openAttachment(a) {
  const url = await attachmentUrl(a.file);
  if (!url) return notice("It isn't in Google Drive yet. It comes when the phone next syncs");
  if (isPdf(a)) window.open(url, "_blank", "noopener");
  else { $("lightbox").querySelector("img").src = url; $("lightbox").hidden = false; }
}
$("lightbox").onclick = () => ($("lightbox").hidden = true);
document.addEventListener("keydown", (e) => { if (e.key === "Escape") $("lightbox").hidden = true; });

/** Pictures (made small as the app makes them: at most 2048 pixels a side, JPEG quality 82) or PDFs put in Drive and into the open note. */
async function attachFiles(fileList, pdf) {
  const note = open;
  for (const file of fileList) {
    try {
      if (pdf && file.size > 50 * 1024 * 1024) { notice(`${file.name} is over 50 MB`); continue; }
      const blob = pdf ? file : await shrinkPicture(file);
      const name = cleanName(file.name) || (pdf ? "Document.pdf" : "Picture.jpg");
      const id = Array.from(crypto.getRandomValues(new Uint8Array(10)), (b) => b.toString(16).padStart(2, "0")).join("");
      const fileName = `${id}.${pdf ? "pdf" : "jpg"}`;
      notice(`Adding ${name}…`);
      const folder = attachmentsFolder() || (await create("attachments", root, { miApp: "notes", miRole: "attachments" }).then((d) => (items.push(d), d)));
      const meta = { name: fileName, parents: [folder.id], appProperties: { miApp: "notes", miAttachment: fileName }, mimeType: pdf ? "application/pdf" : "image/jpeg" };
      const form = new FormData();
      form.append("metadata", new Blob([JSON.stringify(meta)], { type: "application/json" }));
      form.append("file", blob);
      const r = await fetch(`${UPLOAD}/files?uploadType=multipart&fields=${FIELDS}`, { method: "POST", headers: { Authorization: "Bearer " + token }, body: form });
      if (r.status === 401) throw Object.assign(new Error("signed out"), { code: 401 });
      if (!r.ok) throw Object.assign(new Error(await r.text()), { code: r.status });
      items.push(await r.json());
      urls.set(fileName, URL.createObjectURL(blob));
      note.uploaded.push(fileName);
      if (open !== note) continue; // (closed meanwhile: the file's in Drive, but on no note; the phone leaves it)
      // into the text at the cursor, on a line of its own
      editor.chain().focus().insertContent({ type: "attachment", attrs: { file: fileName, name } }).run();
      $("notice").hidden = true;
    } catch (e) { failed(e); }
  }
}
async function shrinkPicture(file) {
  const img = await createImageBitmap(file, { imageOrientation: "from-image" });
  const k = Math.min(1, 2048 / Math.max(img.width, img.height));
  const c = Object.assign(document.createElement("canvas"), { width: Math.round(img.width * k), height: Math.round(img.height * k) });
  c.getContext("2d").drawImage(img, 0, 0, c.width, c.height);
  return new Promise((done) => c.toBlob(done, "image/jpeg", 0.82));
}
$("pickpictures").onchange = (e) => { attachFiles([...e.target.files], false); e.target.value = ""; };
$("pickpdfs").onchange = (e) => { attachFiles([...e.target.files], true); e.target.value = ""; };

/** Attachments taken out of the open note (or put in here and taken out again), once it's saved without them: their files go from Drive (to its trash). */
function trashDetached(kept) {
  for (const file of [...open.attachedAt, ...open.uploaded].filter((f) => !kept.includes(f))) {
    const d = items.find((x) => x.appProperties?.miAttachment === file);
    if (d) update(d.id, { trashed: true }).catch(() => {});
  }
}

function words(md) { return (md.replace(/^# .*$/m, "").replace(/<[^>]+>/g, " ").replace(/[#>*_~`\[\]()-]/g, " ").match(/[\p{L}\p{N}']+/gu) || []).length; }

/** The bar above the page: which folder the note is in, when it was saved and its words, and how saving is going. */
function noteBar(state) {
  if (!open) return;
  $("crumb").innerHTML = `${esc(folderName(open.parent) || "All Notes")}${open.pinned || (open.file && pinned(open.file)) ? ` <span class="pin">${svg("keep")}</span>` : ""}${bell(open.file)}`;
  meta();
  $("state").textContent = state ?? (dirty ? "Saves when you close it" : open.file ? "Saved to Google Drive" : "New note");
  $("state").classList.toggle("unsaved", dirty || state === "Not saved");
}
function meta() {
  const n = words(pending);
  $("meta").textContent = `${open.file ? "Edited " + when(open.file.modifiedTime) + " · " : ""}${n === 1 ? "1 word" : n + " words"}`;
}

/** Closing the note saves it (when it changed) and syncs. If it couldn't be saved, it stays open. */
async function closeNote() {
  if (closing) return;
  closing = true;
  const ok = await saveNote();
  closing = false;
  if (!ok) return;
  closeEditor();
  render();
  sync();
}
$("back").onclick = closeNote;

function closeEditor() {
  editor?.destroy(); editor = null; open = null; panel = null;
  $("panel").hidden = true; $("note").hidden = true; $("home").hidden = false;
}

// closing the tab can't wait for Google Drive: ask before losing what isn't saved
window.addEventListener("beforeunload", (e) => { if (open && dirty) e.preventDefault(); });

const blank = (md) => !md.replace(/^#\s*/, "").trim();

/** Saves the open note: a new one is made in Drive (unless it's empty); a changed one is written back. */
async function saveNote() {
  if (!open) return true;
  if (!dirty) { trashDetached(attachmentsIn(open.text).map((a) => a.file)); return true; }
  noteBar("Saving…");
  const text = pending, f = open.file;
  try {
    if (!f) {
      if (!blank(text)) {
        const c = await create(nameIn(open.parent, titleFrom(text)), open.parent, props(open.pinned, open.color), text);
        remember(c, text); items.push(c);
      }
    } else {
      // changed (or deleted) somewhere else since it was opened: keep both, as the app does
      const now = await api("GET", `${API}/files/${f.id}?fields=${FIELDS}`);
      if (now.trashed || now.md5Checksum !== open.md5) {
        const c = await create(nameIn(parentOf(now), (titleFrom(text) || "Untitled") + " (from the web)"), parentOf(now), props(open.pinned, open.color), text);
        remember(c, text); items.push(c);
        notice("This note changed somewhere else. Yours was kept as a copy");
      } else {
        Object.assign(f, now); // (named for the folder it's in now)
        const r = await update(f.id, { name: nameIn(parentOf(f), titleFrom(text), f) }, { content: text });
        Object.assign(f, r); remember(f, text);
      }
    }
    trashDetached(blank(text) && !f ? [] : attachmentsIn(text).map((a) => a.file));
    dirty = false;
    return true;
  } catch (e) { noteBar("Not saved"); failed(e); return false; }
}

$("notemenubtn").onclick = () => noteMenu($("notemenubtn"), open.file);

// ---- the tool Pill and its panels (the app's FormatPill, Aa and + panels)

const TEXT_COLORS = [null, "#E5484D", "#F76B15", "#E2A300", "#30A46C", "#12A594", "#0090FF", "#8E4EC6", "#D6409F", "#8B8D98"];
const HIGHLIGHTS = [null, "#FFD43B", "#69DB7C", "#4DABF7", "#F783AC", "#FFA94D", "#B197FC"];
const STYLES = [["Title", 1], ["Heading", 2], ["Subheading", 3], ["Body", 0]];

const chain = () => editor.chain().focus();
const active = (name, attrs) => !!editor?.isActive(name, attrs);

/** Lights up the tools for the formatting at the cursor, and redraws an open panel. */
function renderTools() {
  if (!editor) return;
  const on = { format: panel === "format", insert: panel === "insert", bold: active("bold"), check: active("taskList"), bullet: active("bulletList"), number: active("orderedList") };
  $("tools").querySelectorAll(".tool").forEach((b) => b.classList.toggle("on", !!on[b.dataset.tool]));
  renderPanel();
}

// pressing a tool keeps the cursor where it was in the note (as the app's Pill), so typing carries on there
$("tools").addEventListener("mousedown", (e) => e.preventDefault());
$("tools").onclick = (e) => {
  const t = e.target.closest(".tool")?.dataset.tool; if (!t || !editor) return;
  if (t === "format" || t === "insert") { panel = panel === t ? null : t; swatches = null; renderTools(); return; }
  ({ bold: () => chain().toggleBold().run(), check: () => chain().toggleTaskList().run(), bullet: () => chain().toggleBulletList().run(), number: () => chain().toggleOrderedList().run() })[t]();
};

function btn(act, icon, label, { on = false, disabled = false, outlined = false, bar = null } = {}) {
  return `<button class="btn ${on ? "on" : ""} ${outlined ? "outlined" : ""}" data-act="${act}" aria-label="${label}" title="${label}" ${disabled ? "disabled" : ""}>${svg(icon)}${bar ? `<span class="bar" style="background:${bar}"></span>` : ""}</button>`;
}

function renderPanel() {
  const el = $("panel");
  if (!panel || !editor) { el.hidden = true; el.innerHTML = ""; return; }
  el.hidden = false;
  const head = `<div class="panel-head">${panel === "format" ? `<button class="icon" data-act="undo" aria-label="Undo" title="Undo" ${editor.can().undo() ? "" : "disabled"}>${svg("undo")}</button><button class="icon" data-act="redo" aria-label="Redo" title="Redo" ${editor.can().redo() ? "" : "disabled"}>${svg("redo")}</button>` : `<span class="panel-title">Insert</span>`}<span class="grow"></span><button class="close" data-act="close" aria-label="Close" title="Close">${svg("close")}</button></div>`;
  if (panel === "insert") {
    const tile = (act, icon, label) => `<button class="tile" data-act="${act}">${svg(icon)}${label}</button>`;
    el.innerHTML = head + `<div class="tiles">${tile("divider", "horizontal_rule", "Divider")}${tile("quote", "format_quote", "Quote")}${tile("code", "code", "Code Block")}${tile("callout", "info", "Callout")}${tile("picture", "image", "Picture")}${tile("pdf", "picture_as_pdf", "PDF")}</div>`;
    return;
  }
  const level = [1, 2, 3].find((l) => active("heading", { level: l })) || 0;
  const style = editor.isActive("title") ? -1 : level;
  const ts = editor.getAttributes("textStyle"), hl = editor.getAttributes("highlight");
  const align = ["center", "right"].find((a) => editor.isActive({ textAlign: a })) || "left";
  const inList = active("bulletList") || active("orderedList") || active("taskList");
  const item = active("taskItem") ? "taskItem" : "listItem";
  const pt = sizeAt(editor);
  el.innerHTML = head + `<div class="rows">
    <div class="group styles">${STYLES.map(([name, l]) => `<button class="btn ${style === l ? "on" : ""}" data-act="style" data-level="${l}">${name}</button>`).join("")}</div>
    <div class="row">
      <div class="group" style="flex:4">${btn("bold", "format_bold", "Bold", { on: active("bold") })}${btn("italic", "format_italic", "Italic", { on: active("italic") })}${btn("underline", "format_underlined", "Underline", { on: active("underline") })}${btn("strike", "format_strikethrough", "Strikethrough", { on: active("strike") })}</div>
      <div class="group" style="flex:1">${btn("clear", "format_clear", "Clear formatting", { outlined: true })}</div>
    </div>
    <div class="row">
      <div class="group size" style="flex:3">${btn("smaller", "remove", "Smaller", { disabled: pt <= SIZES[0] })}<span class="btn"><input id="sizebox" type="number" min="9" max="68" value="${pt}" aria-label="Text size"></span>${btn("bigger", "add", "Bigger", { disabled: pt >= SIZES[SIZES.length - 1] })}</div>
      <div class="group" style="flex:2">${btn("colors", "format_color_text", "Text color", { on: swatches === "color", bar: ts.color || "rgb(var(--md-outline))" })}${btn("highlights", "ink_highlighter", "Highlight", { on: swatches === "highlight", bar: hl.color || "rgb(var(--md-outline))" })}</div>
    </div>
    <div class="row">
      <div class="group" style="flex:3">${btn("left", "format_align_left", "Align left", { on: align === "left" })}${btn("center", "format_align_center", "Align center", { on: align === "center" })}${btn("right", "format_align_right", "Align right", { on: align === "right" })}</div>
      <div class="group" style="flex:2">${btn("outdent", "format_indent_decrease", "Decrease indent", { disabled: !inList || !editor.can().liftListItem(item) })}${btn("indent", "format_indent_increase", "Increase indent", { disabled: !inList || !editor.can().sinkListItem(item) })}</div>
    </div>
    ${swatches ? `<div class="swatches">${(swatches === "color" ? TEXT_COLORS : HIGHLIGHTS).map((c) => {
      const cur = swatches === "color" ? ts.color : hl.color;
      const on = (c || null) === (cur ? cur.toUpperCase() : null);
      return `<button class="swatch ${on ? "on" : ""}" data-act="swatch" data-color="${c || ""}" aria-label="${c || "None"}" title="${c || "None"}" style="background:${c ? (swatches === "highlight" ? c + "99" : c) : "rgb(var(--md-surface-container-highest))"}">${!c ? svg(swatches === "color" ? "format_color_text" : "ink_highlighter") : on ? `<span style="color:#fff">${svg("check")}</span>` : ""}</button>`;
    }).join("")}</div>` : ""}
  </div>`;
  const box = $("sizebox");
  box.onchange = () => { const v = parseInt(box.value, 10); if (v) setSize(editor, v); };
  box.onkeydown = (e) => { if (e.key === "Enter") { e.preventDefault(); box.blur(); } };
}

// the panels act on what's selected, and keep it selected (a button press mustn't take the selection away)
$("panel").addEventListener("mousedown", (e) => { if (e.target.tagName !== "INPUT") e.preventDefault(); });
$("panel").onclick = (e) => {
  const b = e.target.closest("[data-act]"); if (!b || b.disabled || !editor) return;
  const item = active("taskItem") ? "taskItem" : "listItem";
  const pt = sizeAt(editor);
  const act = {
    close: () => { panel = null; swatches = null; },
    undo: () => chain().undo().run(), redo: () => chain().redo().run(),
    style: () => { const l = +b.dataset.level; l ? chain().setHeading({ level: l }).run() : chain().setParagraph().run(); },
    bold: () => chain().toggleBold().run(), italic: () => chain().toggleItalic().run(),
    underline: () => chain().toggleUnderline().run(), strike: () => chain().toggleStrike().run(),
    clear: () => chain().unsetAllMarks().run(),
    smaller: () => setSize(editor, [...SIZES].reverse().find((s) => s < pt) ?? SIZES[0]),
    bigger: () => setSize(editor, SIZES.find((s) => s > pt) ?? SIZES[SIZES.length - 1]),
    colors: () => { swatches = swatches === "color" ? null : "color"; },
    highlights: () => { swatches = swatches === "highlight" ? null : "highlight"; },
    swatch: () => {
      const c = b.dataset.color;
      if (swatches === "color") (c ? chain().setColor(c) : chain().unsetColor()).run();
      else (c ? chain().setHighlight({ color: c }) : chain().unsetHighlight()).run();
    },
    left: () => chain().unsetTextAlign().run(), center: () => chain().setTextAlign("center").run(), right: () => chain().setTextAlign("right").run(),
    indent: () => chain().sinkListItem(item).run(), outdent: () => chain().liftListItem(item).run(),
    divider: () => chain().setHorizontalRule().run(), quote: () => chain().toggleBlockquote().run(),
    code: () => chain().toggleCodeBlock().run(), callout: () => chain().toggleCallout().run(),
    picture: () => $("pickpictures").click(), pdf: () => $("pickpdfs").click(),
  }[b.dataset.act];
  act?.();
  if (panel === "insert" && b.classList.contains("tile")) panel = null; // as the app: inserting closes the + panel
  renderTools();
};

start();
export { preview }; // (for checking the rows in a browser)
