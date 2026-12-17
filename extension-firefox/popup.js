/* UDM add-on – panel (works as toolbar popup, docked side panel, and full-page download manager) */
const api = VG.api;
const $ = (id) => document.getElementById(id);
const params = new URLSearchParams(location.search);
const MODE = params.get("full") ? "full" : params.get("panel") ? "panel" : "popup";
const IS_FIREFOX = typeof browser !== "undefined" && /Firefox\//.test(navigator.userAgent);
let settings = Object.assign({}, VG.DEFAULTS);
let info = null, currentTab = null, foundKey = "", online = false, filter = "all";

document.body.classList.add(MODE);
function show(id, on) { (typeof id === "string" ? $(id) : id).classList.toggle("hidden", !on); }
function el(tag, cls, text) { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; }
function fmtSize(b) { if (!b) return ""; const u = ["B", "KB", "MB", "GB"]; let i = 0; while (b >= 1024 && i < 3) { b /= 1024; i++; } return b.toFixed(i > 1 ? 1 : 0) + " " + u[i]; }
function shortName(u) { try { const x = new URL(u); return decodeURIComponent(x.pathname.split("/").filter(Boolean).slice(-2).join("/")) || x.hostname; } catch (e) { return u; } }
function fmtDur(s) { s = Math.round(s); const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), x = s % 60;
  return (h ? h + ":" + String(m).padStart(2, "0") : m) + ":" + String(x).padStart(2, "0"); }

const manifest = api.runtime.getManifest();
$("ver").textContent = "v" + VG.VERSION_LABEL;

// ---------- add-on updates (from GitHub through the UDM app, or from the store) ----------
const MINE = VG.api.runtime.getManifest().version;
function paintUpdate(a, result) {
  $("updVer").textContent = "you have " + MINE;
  const btn = $("updBtn");
  show("updHelp", false);
  if (result && !result.ok) {
    $("updMsg").textContent = `Version ${result.version} was downloaded, but your browser loads the add-on from another folder.`;
    $("updHelp").textContent = "";
    $("updHelp").append(`Remove UDM from the browser's add-ons page and load it once from: ${result.folder} – from then on this button updates it. `);
    const c = el("button", "link", "Copy the location");
    c.onclick = () => { navigator.clipboard.writeText(result.folder); c.textContent = "Copied ✓"; };
    $("updHelp").append(c);
    show("updHelp", true);
  } else if (result && result.ok && Date.now() - result.ts < 600000) {
    $("updMsg").textContent = `✅ Updated to ${result.version}.`;
  } else if (!a) {
    $("updMsg").textContent = "Checking…";
  } else if (a.problem) {
    $("updMsg").textContent = a.problem;
  } else if (a.newer) {
    $("updMsg").innerHTML = "";
    $("updMsg").append("New version ", el("b", "", a.latest), " is out on GitHub.");
  } else {
    $("updMsg").textContent = `✓ You have the newest version (${a.latest || MINE}).`;
  }
  const newer = !!(a && a.newer);
  btn.disabled = !newer;
  btn.textContent = newer ? `⬆️ Update to ${a.latest}` : "⬆️ Update add-on";
  show("updBanner", newer);
  if (newer) $("updBannerV").textContent = a.latest;
}
async function loadUpdate(force) {
  const st = await VG.api.storage.local.get(["addon_update", "addon_update_result"]);
  paintUpdate(st.addon_update, st.addon_update_result);
  if (force || !st.addon_update || Date.now() - (st.addon_update.ts || 0) > 3600000) {
    try { paintUpdate(await VG.send({ type: "addonCheck", force }), st.addon_update_result); } catch (e) {}
  }
}
async function doUpdate() {
  $("updBtn").disabled = true; $("updBannerBtn").disabled = true;
  $("updMsg").textContent = "Downloading the new add-on from GitHub…";
  try {
    const r = await VG.send({ type: "addonUpdate" });
    if (r.reloading) $("updMsg").textContent = "Installed – the add-on restarts now. Open UDM again in a moment.";
    else if (r.upToDate) $("updMsg").textContent = `✓ You have the newest version (${r.latest}).`;
    else if (r.store) $("updMsg").textContent = r.message;
  } catch (e) {
    $("updMsg").textContent = e.message || String(e);
    $("updBtn").disabled = false;
  }
  $("updBannerBtn").disabled = false;
}
$("updBtn").onclick = doUpdate;
$("updBannerBtn").onclick = doUpdate;
$("updCheck").onclick = () => { $("updMsg").textContent = "Checking…"; loadUpdate(true); };
loadUpdate(false);
$("ver2").textContent = VG.VERSION_LABEL;

/* ---------------- tabs ---------------- */
function openTab(t) {
  document.querySelectorAll(".tabs button").forEach(b => b.classList.toggle("on", b.dataset.tab === t));
  ["dl", "mgr", "set"].forEach(x => show("tab-" + x, x === t));
  if (t === "mgr") refreshJobs();
  if (t === "set") paintSettings();
}
document.querySelectorAll(".tabs button").forEach(b => b.onclick = () => openTab(b.dataset.tab));

/* ---------------- header buttons ---------------- */
$("fullBtn").onclick = async () => { await VG.send({ type: "openManager" }).catch(() => {}); if (MODE === "popup") window.close(); };
$("dockBtn").onclick = () => dockNow();
if (MODE === "full") $("fullBtn").classList.add("hidden");
if (MODE === "panel") { $("dockBtn").textContent = "✕"; $("dockBtn").title = "Close the side panel"; $("dockBtn").onclick = () => window.close(); }
const canDock = !!(api.sidePanel && api.sidePanel.open) || !!(IS_FIREFOX && api.sidebarAction);
if (!canDock && MODE !== "panel") $("dockBtn").classList.add("hidden");

async function dockNow() {
  try {
    if (api.sidePanel && api.sidePanel.open) {
      const w = await api.windows.getCurrent();
      await api.sidePanel.open({ windowId: w.id });
    } else if (api.sidebarAction) {
      await api.sidebarAction.open();
    }
    if (MODE === "popup") window.close();
  } catch (e) { alert("Couldn't open the side panel: " + e.message); }
}

/* ---------------- start ---------------- */
async function hasHostAccess() {
  if (!api.permissions || !api.permissions.contains) return true;
  try { return await api.permissions.contains({ origins: ["http://127.0.0.1:5757/*"] }); } catch (e) { return true; }
}

async function init() {
  settings = await VG.getSettings();
  applySettingsToUI();
  if (MODE === "full") openTab("mgr");
  if (!(await hasHostAccess())) { $("status").textContent = "needs access"; show("perm", true); show("tab-dl", false); return; }
  await checkApp();
  loadTab();
  refreshJobs();
  setInterval(refreshJobs, 1000);
  setInterval(checkApp, 5000);
  if (MODE === "panel") {           // the side panel stays open: follow the tab you're looking at
    api.tabs.onActivated.addListener(() => setTimeout(loadTab, 150));
    api.tabs.onUpdated.addListener((id, ch, tab) => { if (tab.active && (ch.url || ch.status === "complete")) loadTab(); });
  }
  setInterval(refreshFound, 1500);
}

async function checkApp() {
  try {
    const p = await VG.send({ type: "ping" });
    online = true;
    $("status").textContent = "● app running"; $("status").className = "status on";
    $("appInfo").textContent = `App ${p.version_label || p.version} · engine ${p.engine || "?"} · saving to ${p.folder}`;
    show("offline", false);
  } catch (e) {
    online = false;
    $("status").textContent = "● app not running"; $("status").className = "status off";
    show("offline", true);
  }
}

async function loadTab() {
  try {
    const [tab] = await api.tabs.query({ active: true, lastFocusedWindow: true });
    if (!tab || (currentTab && tab.id === currentTab.id && tab.url === currentTab.url)) return;
    currentTab = tab; foundKey = ""; info = null;
    show("preview", false); show("perr", false); show("pageEmpty", true);
    renderList(null);
    offerPageList(tab.url || "");
    paintQuick();
    $("pageEmpty").textContent = "Open a YouTube, Instagram or Pinterest video, or paste a link:";
    if (/^https?:/.test(tab.url || "") && !tab.url.startsWith(VG.BASE)) {
      $("url").value = VG.cleanUrl(tab.url);
      if (VG.siteOf(tab.url)) { show("pageEmpty", false); if (online) fetchInfo(); }
      else $("pageEmpty").textContent = "Not a YouTube/Instagram/Pinterest video page – many other sites still work, try Fetch.";
    } else $("url").value = "";
    refreshFound();
  } catch (e) {}
}

/* ---------------- download tab ---------------- */
function applySettingsToUI() {
  try { paintQuick(); } catch (e) {}
  document.querySelectorAll("#mode button").forEach(b => b.classList.toggle("on", b.dataset.v === settings.mode));
  show("qWrap", settings.mode === "video"); show("aWrap", settings.mode === "audio");
  $("quality").value = settings.quality; if (!$("quality").value) $("quality").value = "best";
  $("afmt").value = settings.audio_format;
  $("cookies").value = settings.cookies;
  $("compat").checked = settings.mac_compat;
  $("all").checked = settings.all_items;
}
async function save(patch) { settings = await VG.saveSettings(patch); applySettingsToUI(); paintSettings(); }

document.querySelectorAll("#mode button").forEach(b => b.onclick = () => save({ mode: b.dataset.v }));
$("quality").onchange = () => save({ quality: $("quality").value });
$("afmt").onchange = () => save({ audio_format: $("afmt").value });
$("cookies").onchange = () => save({ cookies: $("cookies").value });
$("compat").onchange = () => save({ mac_compat: $("compat").checked });
$("all").onchange = () => save({ all_items: $("all").checked });
$("retry").onclick = () => location.reload();
$("grant").onclick = async () => {
  try { await api.permissions.request({ origins: ["http://127.0.0.1:5757/*", "http://localhost:5757/*", "<all_urls>"] }); } catch (e) {}
  location.reload();
};
$("fetch").onclick = fetchInfo;

// ---------- playlists & Pinterest boards ----------
let listMode = "";          // "playlist" / "board": the buttons under the link box
let currentList = null;     // the list shown with tick boxes
const LIST_HINT = { playlist: "Paste a playlist link (YouTube, Bilibili, Vimeo, SoundCloud…)", board: "Paste a Pinterest board link" };
function setListMode(m) {
  listMode = listMode === m ? "" : m;
  $("plBtn").classList.toggle("on", listMode === "playlist");
  $("bdBtn").classList.toggle("on", listMode === "board");
  $("url").placeholder = LIST_HINT[listMode] || "Paste a link…";
  if ($("url").value.trim()) fetchInfo();
}
$("plBtn").onclick = () => setListMode("playlist");
$("bdBtn").onclick = () => setListMode("board");

/** On a playlist / board page: offer it in one click. */
function pageListOf(u) {
  try {
    const x = new URL(u);
    const list = x.searchParams.get("list");
    if (/(^|\.)youtube\.com$/.test(x.hostname) && list && !/^(RD|UL|LL|WL)/.test(list))
      return { mode: "playlist", url: "https://www.youtube.com/playlist?list=" + list, label: "📋 Download this whole playlist" };
    const seg = x.pathname.split("/").filter(Boolean);
    if (/(^|\.)pinterest\./.test(x.hostname) && seg.length === 2 && !["pin", "search", "ideas", "today", "_"].includes(seg[0]))
      return { mode: "board", url: x.origin + x.pathname, label: "📌 Download this whole board" };
    if (/bilibili\.com$/.test(x.hostname) && (x.searchParams.get("p") || /\/(lists|favlist|collectiondetail|channel)/.test(x.pathname)))
      return { mode: "playlist", url: u, label: "📋 Show all parts of this playlist" };
  } catch (e) {}
  return null;
}
function offerPageList(u) {
  const p = pageListOf(u);
  show("pageList", !!p);
  if (!p) return;
  $("pageListBtn").textContent = p.label;
  $("pageListBtn").onclick = () => { $("url").value = p.url; listMode = ""; setListMode(p.mode); };
}

function renderList(lst) {
  currentList = lst;
  show("listBox", !!lst);
  if (!lst) { $("dl").textContent = "⬇ Download"; return; }
  const what = lst.kind === "board" ? "📌 Pinterest board" : "📋 Playlist";
  const parts = [lst.videos ? lst.videos + " videos" : "", lst.pictures ? lst.pictures + " pictures" : ""].filter(Boolean).join(" + ");
  $("listHead").textContent = `${what} · ${parts}`;
  $("listNote").textContent = lst.focus ? `This link is item ${lst.focus} of the playlist – only it is ticked. Click “All” to get everything.` : "";
  show("listNote", !!lst.focus);
  show("numWrap", lst.kind === "playlist");
  $("numbered").checked = lst.kind === "playlist";
  const box = $("listItems");
  box.textContent = "";
  lst.items.forEach(it => {
    const row = el("label", "list-item");
    const cb = el("input"); cb.type = "checkbox"; cb.checked = !lst.focus || it.n === lst.focus; cb.dataset.n = it.n;
    cb.onchange = countList;
    row.append(cb);
    if (it.thumbnail) { const im = el("img"); im.src = it.thumbnail; im.loading = "lazy"; row.append(im); } else row.append(el("span", "ph"));
    row.append(el("span", "t", (it.type === "image" ? "🖼 " : "🎬 ") + (it.title || (it.type === "image" ? "Picture " : "Video ") + it.n)));
    row.append(el("span", "d", it.type === "image" ? (it.size || "") : (it.duration ? fmtDur(it.duration) : "")));
    box.append(row);
    if (lst.focus === it.n) setTimeout(() => row.scrollIntoView({ block: "center" }), 50);
  });
  countList();
}
function pickedItems() {
  const on = new Set([...$("listItems").querySelectorAll("input:checked")].map(c => +c.dataset.n));
  return (currentList ? currentList.items : []).filter(it => on.has(it.n));
}
function countList() {
  const n = pickedItems().length;
  $("dl").textContent = `⬇ Download ${n} item${n === 1 ? "" : "s"}`;
  $("dl").disabled = n === 0;
}
$("lAll").onclick = () => { $("listItems").querySelectorAll("input").forEach(c => c.checked = true); countList(); };
$("lNone").onclick = () => { $("listItems").querySelectorAll("input").forEach(c => c.checked = false); countList(); };
$("url").addEventListener("keydown", e => { if (e.key === "Enter") fetchInfo(); });
$("more").onclick = () => VG.send({ type: "openApp", url: $("url").value.trim() }).catch(() => {});

async function fetchInfo() {
  const url = $("url").value.trim();
  if (!url) return;
  show("perr", false); show("preview", false);
  $("fetch").disabled = true; $("fetch").textContent = "…";
  try {
    info = await VG.send({ type: "info", url, as_list: !!listMode });
    renderList(info.list || null);
    if (info.not_list && !info.list) { $("perr").textContent = `This link is a single video, not a ${listMode === "board" ? "Pinterest board" : "playlist"}. You can still download it.`; show("perr", true); }
    $("thumb").src = info.thumbnail || ""; $("thumb").classList.toggle("hidden", !info.thumbnail);
    $("title").textContent = info.title || "Untitled";
    $("meta").textContent = [info.platform, info.uploader, info.duration ? fmtDur(info.duration) : "", info.items > 1 ? info.items + " items" : ""].filter(Boolean).join(" · ");
    show("preview", true); show("pageEmpty", false);
    if (info.heights && info.heights.length) {
      const q = $("quality"), keep = settings.quality;
      q.textContent = "";
      q.append(new Option(`Best (${info.heights[0]}p)`, "best"));
      info.heights.forEach(h => q.append(new Option(h + "p", String(h))));
      q.value = keep; if (!q.value) q.value = "best";
    }
  } catch (e) { $("perr").textContent = e.message; show("perr", true); }
  $("fetch").disabled = false; $("fetch").textContent = "Fetch";
}

$("dl").onclick = async () => {
  const url = $("url").value.trim();
  if (!url) { $("perr").textContent = "Paste a link first."; show("perr", true); return; }
  $("dl").disabled = true;
  try {
    if (currentList && !$("listBox").classList.contains("hidden")) {
      await VG.send({ type: "downloadList", list: currentList, items: pickedItems(), numbered: $("numbered").checked });
      openTab("mgr");
      setTimeout(() => $("dl").disabled = false, 800);
      return;
    }
    await VG.send({ type: "download", url, source: "popup", opts: { title: info && info.title || "", thumbnail: info && info.thumbnail || "" } });
    openTab("mgr");
  } catch (e) { $("perr").textContent = e.message; show("perr", true); }
  setTimeout(() => $("dl").disabled = false, 800);
};

function fmtDur(sec) {
  sec = Math.round(sec || 0); if (!sec) return "";
  const h = Math.floor(sec / 3600), m = Math.floor(sec % 3600 / 60), x = sec % 60;
  return (h ? h + ":" + String(m).padStart(2, "0") : m) + ":" + String(x).padStart(2, "0");
}
function fmtRate(bps) { return !bps ? "" : bps >= 1e6 ? (bps / 1e6).toFixed(1) + " Mbps" : Math.round(bps / 1e3) + " kbps"; }
function qLabel(v) { return v.height + "p" + (v.fps && v.fps > 31 ? Math.round(v.fps) : ""); }

let pageInfo = {};
const infoByUrl = {};
async function refreshFound() {
  if (!currentTab) return;
  let r; try { r = await VG.send({ type: "media", tabId: currentTab.id }); } catch (e) { return; }
  const list = r.media || [];
  const key = list.map(x => x.url).join("|");
  if (key === foundKey) return; foundKey = key;
  show("found", list.length > 0);
  $("foundN").textContent = list.length ? list.length + " found" : "";
  const box = $("foundList"); box.textContent = "";
  const pageKey = currentTab.id + " " + currentTab.url;
  if (list.length && pageInfo.key !== pageKey) {          // read the video's name from this page (again per tab)
    try { pageInfo = await VG.send({ type: "pageVideo", tabId: currentTab.id }) || {}; } catch (e) { pageInfo = {}; }
    pageInfo.key = pageKey;
  }
  const sorted = list.slice().sort((a, b) => (b.url === r.best) - (a.url === r.best));   // the best guess first
  for (const m of sorted) {
    const name = pageInfo.name || m.title || currentTab.title || shortName(m.url);
    const row = el("div", "media");
    const top = el("div", "mt");
    top.append(el("span", "kind" + (m.url === r.best ? " best" : ""), (m.url === r.best ? "★ " : "") + m.kind));
    const nm = el("span", "nm vname", name); nm.title = name + "\n" + m.url; top.append(nm);
    const spec = el("div", "spec muted", "⏳ Reading quality…");
    const src = el("div", "src muted", shortName(m.url)); src.title = m.url;
    const acts = el("div", "ma");
    const qsel = el("select", "qsel hidden");
    const d = el("button", "sm", "⬇ Download");
    d.onclick = async () => {
      d.disabled = true;
      try {
        const opts = { title: name, filename: name };
        if (qsel.value) opts.quality = qsel.value;
        await VG.send({ type: "downloadMedia", tabId: currentTab.id, url: m.url, page: m.page, title: name, opts });
        openTab("mgr");
      } catch (e) { $("perr").textContent = e.message; show("perr", true); }
      setTimeout(() => d.disabled = false, 800);
    };
    const t = el("button", "link", "✂ Trim / more options");
    t.onclick = () => VG.send({ type: "openApp", url: m.url, referer: m.page, name }).catch(() => {});
    acts.append(qsel, d, t);
    row.append(top, spec, src, acts); box.append(row);
    row.dataset.url = m.url.split("?")[0];
    paintInfo(m, spec, qsel).then(hideParts);
  }
}

// A stream with several qualities lists its single-quality playlists too: show those as part of it, not again
function hideParts() {
  const parts = new Set();
  for (const u in infoByUrl) for (const x of (infoByUrl[u].parts || [])) parts.add(x.split("?")[0]);
  let n = 0;
  document.querySelectorAll("#foundList .media").forEach(row => {
    const hide = parts.has(row.dataset.url);
    row.classList.toggle("hidden", hide); if (!hide) n++;
  });
  $("foundN").textContent = n ? n + " found" : "";
}

async function paintInfo(m, spec, qsel) {
  let info = infoByUrl[m.url];
  if (!info) {
    try { info = await VG.send({ type: "mediaInfo", url: m.url, page: m.page }); } catch (e) { info = { error: e.message }; }
    if (!info.error) infoByUrl[m.url] = info;
  }
  const vs = info.variants || [];
  const parts = [];
  if (vs.length) {
    const best = vs[0];
    parts.push(vs.length > 1 ? `${qLabel(vs[vs.length - 1])} – ${qLabel(best)}` : qLabel(best));
    if (best.bandwidth) parts.push(fmtRate(best.bandwidth));
  } else if (pageInfo.height) parts.push(pageInfo.height + "p");     // what the page is playing
  if (info.live) parts.push("🔴 Live");
  else if (info.duration || pageInfo.duration) parts.push("⏱ " + fmtDur(info.duration || pageInfo.duration));
  if (m.size || info.size) parts.push(fmtSize(m.size || info.size));
  spec.textContent = parts.length ? parts.join(" · ")
    : info.error ? "Couldn't read the quality" + (/isn't running|fetch|Failed/i.test(info.error) ? " (is UDM running?)" : "") : "";
  if (vs.length > 1) {
    qsel.textContent = "";
    for (const v of vs) {
      const o = el("option", "", qLabel(v) + (v.bandwidth ? " · " + fmtRate(v.bandwidth) : ""));
      o.value = String(v.height); qsel.append(o);
    }
    qsel.value = String(vs[0].height);
    qsel.title = "Quality to download";
    show(qsel, true);
  }
}

/* ---------------- download manager tab ---------------- */
document.querySelectorAll("#filters button").forEach(b => b.onclick = () => { filter = b.dataset.f;
  document.querySelectorAll("#filters button").forEach(x => x.classList.toggle("on", x === b)); refreshJobs(); });
$("search").addEventListener("input", () => refreshJobs());
$("clear").onclick = async () => { await VG.send({ type: "clearJobs" }).catch(() => {}); refreshJobs(); };
const ACTIVE = j => !["done", "error", "cancelled", "paused"].includes(j.status);

async function refreshJobs() {
  let jobs = [];
  try { jobs = (await VG.send({ type: "appJobs" })).jobs || []; } catch (e) { return; }
  const act = jobs.filter(ACTIVE).length;
  $("activeN").textContent = act; show("activeN", act > 0);
  $("jobCount").textContent = act ? `${act} active · ${jobs.length} total` : (jobs.length ? `${jobs.length} total` : "");
  if ($("tab-mgr").classList.contains("hidden")) return;
  const q = $("search").value.trim().toLowerCase();
  const shown = jobs.filter(j => filter === "all" || (filter === "active" && ACTIVE(j)) || (filter === "done" && j.status === "done") || (filter === "failed" && ["error", "cancelled"].includes(j.status)))
    .filter(j => !q || [j.title, j.filename, j.url].join(" ").toLowerCase().includes(q));
  const box = $("jobs"); box.textContent = "";
  if (!shown.length) { box.append(el("div", "muted", jobs.length ? "No downloads match." : "Nothing yet. Downloads from the app, this add-on and your phone all show up here.")); return; }
  for (const j of shown.slice(0, MODE === "full" ? 200 : 40)) {
    const row = el("div", "job " + j.status);
    const th = el("img", "th"); th.alt = "";
    if (j.thumbnail) { th.src = j.thumbnail; th.onerror = () => th.remove(); }
    const b = el("div", "jb");
    const st = { done: "✓ Done", error: "Failed", cancelled: "Cancelled", cancelling: "Cancelling…", converting: "Converting…",
      paused: "⏸ Paused", pausing: "Pausing…", connecting: "Connecting…",
      processing: "Finishing…", queued: "Waiting…", starting: "Starting…" }[j.status] || (j.indeterminate ? "Downloading…" : Math.round(j.percent) + "%");
    const label = j.status === "done" ? (j.filename || j.title) : (j.title || j.filename);
    const top = el("div", "jt"); const nm = el("span", "nm", label || j.url); nm.title = j.filename || j.url;
    top.append(nm, el("span", "muted", st)); b.append(top);
    const bar = el("div", "bar" + ((j.indeterminate && j.status === "downloading") || ["converting", "processing", "starting"].includes(j.status) ? " ind" : ""));
    const f = el("div"); f.style.width = (["done", "error", "cancelled"].includes(j.status) ? 100 : (j.percent || 2)) + "%"; bar.append(f); b.append(bar);
    const acts = el("div", "acts");
    const meta = [j.trim ? "✂ " + j.trim : "", fmtSize(j.size), j.status === "downloading" ? [j.speed, j.eta && "ETA " + j.eta].filter(Boolean).join(" · ") : ""].filter(Boolean).join(" · ");
    if (meta) acts.append(el("span", "muted", meta));
    const btn = (t, fn) => { const x = el("button", "link", t); x.onclick = fn; acts.append(x); };
    const act = (a) => VG.send({ type: "jobAction", action: a, job_id: j.id }).then(refreshJobs).catch(e => alert(e.message));
    if (j.status === "done") {
      if (j.exists) { btn("▶ Open", () => act("open")); btn("📂 Show", () => act("reveal")); }
      else acts.append(el("span", "muted", "file moved/deleted"));
    } else if (j.status === "paused") { btn("▶ Resume", () => act("resume")); btn("✕ Cancel", () => act("cancel")); }
    else if (j.status === "error" && j.needs_refresh) btn("🔄 Refresh link", () => VG.send({ type: "openRefresh", job_id: j.id }).catch(() => {}));
    else if (j.status === "error") btn(j.kind === "file" && j.resumable ? "▶ Resume" : "↻ Retry", () => act(j.kind === "file" ? "resume" : "retry"));
    else if (j.status === "cancelled") btn("↻ Retry", () => act("retry"));
    else if (!["cancelling", "pausing"].includes(j.status)) { btn("⏸ Pause", () => act("pause")); btn("✕ Cancel", () => act("cancel")); }
    if (!ACTIVE(j)) btn("Remove", () => act("remove"));
    if (j.status === "error") b.append(el("div", "err", (j.error || "").slice(0, 300)));
    if (j.warning) b.append(el("div", "warn", "⚠ " + j.warning));
    b.append(acts); if (j.thumbnail) row.append(th); row.append(b); box.append(row);
  }
}

/* ---------------- settings tab ---------------- */
async function paintSettings() {
  $("dock").checked = !!settings.dock;
  $("btn").checked = settings.show_button;
  $("vpanel").checked = settings.video_panel !== false;
  $("nStart").checked = settings.notify_start; $("nDone").checked = settings.notify_done;
  $("catchDl").checked = settings.catch_downloads; $("catchTypes").value = settings.catch_types;
  $("catchMode").value = settings.catch_mode || "all"; paintCatch();
  if (!canDock) { $("dock").disabled = true; $("dockLbl").textContent = "Side panel isn't supported in this browser"; }
  if (IS_FIREFOX) $("dockLbl").textContent = "Open in the sidebar (docked) when I click the UDM icon";
  try {
    if (api.action.getUserSettings) {
      const us = await api.action.getUserSettings();
      show("pinTip", !us.isOnToolbar); show("pinOk", !!us.isOnToolbar);
      $("pinOk").textContent = "📌 UDM is pinned to your toolbar.";
    }
  } catch (e) {}
  const ua = navigator.userAgent;
  $("scPage").textContent = IS_FIREFOX ? "about:addons → ⚙ → Manage Extension Shortcuts"
    : /Edg\//.test(ua) ? "edge://extensions/shortcuts" : /OPR\//.test(ua) ? "opera://extensions/shortcuts"
    : navigator.brave ? "brave://extensions/shortcuts" : "chrome://extensions/shortcuts";
  show("scCopy", !IS_FIREFOX);
}
$("dock").onchange = async () => { await save({ dock: $("dock").checked }); VG.send({ type: "applyDock" }).catch(() => {}); };
$("btn").onchange = () => save({ show_button: $("btn").checked });
// one easy switch for both on-video buttons, plus "off on this site"
function paintQuick() {
  const on = settings.show_button !== false || settings.video_panel !== false;
  $("qOn").checked = on;
  const site = currentTab && /^https?:/.test(currentTab.url || "") ? VG.siteKey(currentTab.url) : "";
  const offHere = site && (settings.buttons_off_sites || []).includes(site);
  show("qSite", on && !!site);
  if (site) {
    $("qSiteTxt").textContent = offHere ? `Off on ${site}.` : `On ${site}:`;
    $("qSiteBtn").textContent = offHere ? "Turn on here" : "Turn off on this site";
    $("qSiteBtn").onclick = () => {
      const list = new Set(settings.buttons_off_sites || []);
      offHere ? list.delete(site) : list.add(site);
      save({ buttons_off_sites: [...list] });
    };
  }
  $("qSub").textContent = !on ? "Off everywhere. Tick to show the ⬇ Download button over videos again."
    : "The ⬇ Download button that appears over videos";
  const offs = settings.buttons_off_sites || [];
  $("offSites").textContent = "";
  if (offs.length) {
    $("offSites").append("Turned off on: ");
    offs.forEach((h, i) => {
      const b = el("button", "link", h + " ✕"); b.title = "Turn it on again on " + h;
      b.onclick = () => save({ buttons_off_sites: offs.filter(x => x !== h) });
      $("offSites").append(b, i < offs.length - 1 ? " · " : "");
    });
  }
}
$("qOn").onchange = () => save({ show_button: $("qOn").checked, video_panel: $("qOn").checked });
$("vpanel").onchange = () => save({ video_panel: $("vpanel").checked });
$("nStart").onchange = () => save({ notify_start: $("nStart").checked });
$("nDone").onchange = () => save({ notify_done: $("nDone").checked });
$("catchDl").onchange = async () => { await save({ catch_downloads: $("catchDl").checked }); paintCatch(); };
$("catchMode").onchange = async () => { await save({ catch_mode: $("catchMode").value }); paintCatch(); };
$("catchTypes").onchange = () => save({ catch_types: $("catchTypes").value.trim() });
$("catchTest").onclick = () => api.tabs.create({ url: VG.BASE + "/api/test-download", active: false });
async function paintCatch() {
  show("typesWrap", settings.catch_mode === "types");
  let r = { log: [], online: false };
  try { r = await VG.send({ type: "takeoverLog" }); } catch (e) {}
  $("catchStatus").textContent = !settings.catch_downloads ? "⏸ Off – the browser downloads files itself."
    : r.online ? "✅ On – new browser downloads go to UDM." : "⚠️ On, but the UDM app isn't running, so the browser downloads files itself.";
  const box = $("catchLog"); box.textContent = "";
  if (r.log.length) box.append(el("div", "", "Recent:"));
  for (const x of r.log.slice(0, 5)) {
    box.append(el("div", "", (x.taken ? "✓ UDM: " : "↩ Browser: ") + (x.name || "") + (x.why ? " – " + x.why : "")));
  }
}
$("nTest").onclick = () => VG.send({ type: "testNotify" }).catch(e => alert(e.message));
$("scCopy").onclick = () => navigator.clipboard.writeText($("scPage").textContent).catch(() => {});
$("folder").onclick = () => VG.send({ type: "reveal" }).catch(() => {});
$("app").onclick = () => VG.send({ type: "openApp" }).catch(() => {});
$("phone").onclick = () => VG.send({ type: "openApp", hash: "phone" }).catch(() => {});

init();
