/* UDM extension – background (service worker in Chrome/Edge/Brave/Opera, event page in Firefox) */
if (typeof VG === "undefined" && typeof importScripts === "function") importScripts("common.js");

const api = VG.api;
const MAX_JOBS = 25;

// ---------- job list (kept in storage so the popup can show it) ----------
async function getJobs() {
  const r = await api.storage.local.get("jobs");
  return r.jobs || [];
}
async function saveJob(job) {
  const jobs = await getJobs();
  const i = jobs.findIndex(j => j.job_id === job.job_id);
  if (i >= 0) jobs[i] = Object.assign(jobs[i], job); else jobs.unshift(job);
  await api.storage.local.set({ jobs: jobs.slice(0, MAX_JOBS) });
  return i >= 0 ? jobs[i] : job;
}

function summarize(p) {
  return {
    status: p.status, percent: p.percent || 0, speed: p.speed || "", eta: p.eta || "",
    filename: p.filename || null, error: p.error || null,
    ...(p.title ? { title: p.title } : {}),            // never wipe a known name with an empty one
  };
}

// ---------- actions ----------
async function startDownload(url, opts = {}, source = "page") {
  const s = await VG.getSettings();
  const o = Object.assign({}, s, opts);
  const clean = VG.cleanUrl(url);
  const body = {
    url: clean, mode: o.mode, quality: o.quality, audio_format: o.audio_format,
    mac_compat: o.mac_compat, cookies: o.cookies, all_items: o.all_items, title: o.title || "",
    referer: o.referer || "", filename: o.filename || "", thumbnail: o.thumbnail || "",
    source: "extension",
  };
  const r = await VG.call("/api/download", body, 15000);
  const job = {
    job_id: r.job_id, url: clean, site: VG.siteOf(clean) || hostOf(clean),
    title: o.title || o.filename || "", mode: o.mode, quality: o.quality, source,
    status: "starting", percent: 0, ts: Date.now(), notified: false,
  };
  await saveJob(job);
  watch(job.job_id);
  if (s.notify_start) {
    notifyBasic("vg-start-" + job.job_id, "⬇️ Download started", o.title || o.filename || hostOf(clean) || clean);
  }
  updateBadge();
  return job;
}

function hostOf(u) { try { return new URL(u).hostname.replace(/^www\./, ""); } catch (e) { return ""; } }

async function progress(jobId) {
  try {
    const p = await VG.call("/api/progress/" + jobId, undefined, 8000);
    const job = await saveJob(Object.assign({ job_id: jobId }, summarize(p)));
    await maybeNotify(job);
    return job;
  } catch (e) {
    if (e.offline) throw e;
    // app restarted and forgot this job
    const job = await saveJob({ job_id: jobId, status: "error", error: "UDM was restarted during this download. Please try again." });
    return job;
  }
}

// background polling so notifications fire even if the tab/popup is closed
const watching = new Set();
async function watch(jobId) {
  if (watching.has(jobId)) return;
  watching.add(jobId);
  try {
    for (let i = 0; i < 3600; i++) {          // up to ~1.5 h
      await new Promise(r => setTimeout(r, 1500));
      let job;
      try { job = await progress(jobId); } catch (e) { break; }
      if (job.status === "done" || job.status === "error" || job.status === "cancelled") break;
    }
  } finally { watching.delete(jobId); updateBadge(); }
}

async function notifyBasic(id, title, message, buttons) {
  if (!api.notifications) return;
  const opts = { type: "basic", iconUrl: api.runtime.getURL("icons/128.png"), title, message: (message || "").slice(0, 200) };
  try {
    if (buttons) { try { await api.notifications.create(id, Object.assign({ buttons }, opts)); return; } catch (e) {} }
    await api.notifications.create(id, opts);       // Firefox has no notification buttons
  } catch (e) {}
}

async function maybeNotify(job) {
  if (job.status === "cancelled") {
    try { api.notifications && api.notifications.clear("vg-start-" + job.job_id); } catch (e) {}
    updateBadge();
    return;
  }
  if (job.notified || (job.status !== "done" && job.status !== "error")) return;
  if (job.status === "error" && job.fallback && !job.notified && !/expired|different file|Refresh download address/i.test(job.error || "")) {
    await saveJob({ job_id: job.job_id, notified: true });
    try { api.notifications && api.notifications.clear("vg-start-" + job.job_id); } catch (e) {}
    giveBackToBrowser(job.url, job.title, job.error);
    VG.call("/api/delete/" + encodeURIComponent(job.job_id), {}, 5000).catch(() => {});
    updateBadge();
    return;
  }
  await saveJob({ job_id: job.job_id, notified: true });
  updateBadge();
  if (!(await VG.getSettings()).notify_done) return;
  const done = job.status === "done";
  try { api.notifications && api.notifications.clear("vg-start-" + job.job_id); } catch (e) {}
  await notifyBasic("vg-" + job.job_id,
    done ? "✅ Download finished" : "⚠️ Download failed",
    done ? (job.filename || job.title || "Saved") : (job.error || "Something went wrong").split("\n")[0],
    done ? [{ title: "▶ Open" }, { title: "📂 Show in folder" }] : undefined);
}

async function updateBadge() {
  try {
    const n = (await getJobs()).filter(j => j.status !== "done" && j.status !== "error" && j.status !== "cancelled").length;
    await api.action.setBadgeText({ text: n ? "↓" + n : "" });
    await api.action.setBadgeBackgroundColor({ color: "#1f9d55" });
  } catch (e) {}
}

// Re-check unfinished jobs (e.g. after the service worker was restarted)
async function refreshUnfinished() {
  const jobs = await getJobs();
  for (const j of jobs) {
    if (!["done", "error", "cancelled"].includes(j.status)) watch(j.job_id);
  }
  return getJobs();
}

// ---------- find streamed ("blob:") and direct videos on any page ----------
// Players that show a blob: link really load an HLS (.m3u8) or DASH (.mpd) playlist, or a video file.
// We watch the page's network requests for those, so UDM can download every piece and join them.
const MANIFEST_TYPES = /(mpegurl|dash\+xml)/i;
const SEGMENT_RE = /\.(ts|m4s|m4a|m4v\?.*range|aac|vtt|webvtt|srt|key|jpg|png|gif|webp)(\?|#|$)/i;
const SKIP_HOSTS = /(googlevideo\.com|doubleclick\.net|googlesyndication|google-analytics|facebook\.com\/tr)/i;
const media = {};            // tabId -> [{url, kind, size, ts, page}]

const mediaLoading = {};     // tabId -> promise, so two streams found at the same moment share one list
function loadMedia(tabId) {
  if (media[tabId]) return Promise.resolve(media[tabId]);
  if (!mediaLoading[tabId]) {
    mediaLoading[tabId] = (async () => {
      try {
        const k = "media_" + tabId;
        const r = api.storage.session ? await api.storage.session.get(k) : {};
        if (!media[tabId]) media[tabId] = r[k] || [];
      } catch (e) { if (!media[tabId]) media[tabId] = []; }
      delete mediaLoading[tabId];
      return media[tabId];
    })();
  }
  return mediaLoading[tabId];
}
function storeMedia(tabId) {
  try { api.storage.session && api.storage.session.set({ ["media_" + tabId]: media[tabId] || [] }); } catch (e) {}
  const n = (media[tabId] || []).length;
  try {
    api.action.setBadgeText({ tabId, text: n ? String(n) : "" });
    api.action.setBadgeBackgroundColor({ tabId, color: "#1a8cff" });
  } catch (e) {}
}
function classify(url, headers) {
  const h = {};
  for (const x of headers || []) h[x.name.toLowerCase()] = x.value || "";
  const ct = (h["content-type"] || "").toLowerCase();
  const path = url.split("?")[0].toLowerCase();
  if (/\.m3u8$/.test(path) || /mpegurl/.test(ct)) return { kind: "HLS stream" };
  if (/\.mpd$/.test(path) || /dash\+xml/.test(ct)) return { kind: "DASH stream" };
  if (/video\/mp2t|iso\.segment/.test(ct) || SEGMENT_RE.test(path)) return null;      // a piece, not the whole thing
  const isVideo = /^video\/(mp4|webm|quicktime|x-matroska|x-m4v)/.test(ct) || /\.(mp4|webm|mov|mkv)$/.test(path);
  if (!isVideo) return null;
  if (/[?&](bytestart|byteend|range)=/.test(url)) return null;                         // partial chunk
  let size = 0;
  const cr = h["content-range"]; const m = cr && cr.match(/\/(\d+)$/);
  size = m ? +m[1] : +(h["content-length"] || 0);
  if (size && size < 300 * 1024) return null;                                         // tiny ads / previews
  return { kind: "Video file", size };
}

api.webRequest && api.webRequest.onHeadersReceived.addListener(async (d) => {
  if (d.tabId < 0 || d.url.startsWith(VG.BASE) || SKIP_HOSTS.test(d.url) || d.statusCode >= 400 || VG.isBlocked(d.url)) return;
  if (!/^https?:/.test(d.url)) return;
  const c = classify(d.url, d.responseHeaders);
  if (!c) return;
  let tab = null;
  try { tab = await api.tabs.get(d.tabId); } catch (e) { return; }
  if (VG.siteOf(tab.url || "") || VG.isBlocked(tab.url || "")) return;   // YouTube/Instagram/Pinterest: the page link works better
  const list = await loadMedia(d.tabId);
  const key = d.url.split("?")[0];
  const i = list.findIndex(x => x.url.split("?")[0] === key);
  const item = { url: d.url, kind: c.kind, size: c.size || 0, ts: Date.now(), page: tab.url, title: tab.title || "" };
  if (i >= 0) list[i] = Object.assign(list[i], item); else list.unshift(item);
  list.splice(30);
  storeMedia(d.tabId);
}, { urls: ["<all_urls>"], types: ["xmlhttprequest", "media", "other", "object"] }, ["responseHeaders"]);

api.tabs.onUpdated.addListener((tabId, info) => {
  // a new page: forget the old page's videos (but keep any this new page already loaded - this notice can come late)
  if (info.status === "loading" && info.url) {
    const now = Date.now();
    media[tabId] = (media[tabId] || []).filter(x => x.page === info.url || now - x.ts < 2000);
    media[tabId].forEach(x => { x.page = info.url; });
    storeMedia(tabId);
  }
});
api.tabs.onRemoved.addListener((tabId) => {
  delete media[tabId];
  try { api.storage.session && api.storage.session.remove("media_" + tabId); } catch (e) {}
});

// Best guess for "the video on this page": a master playlist first, then the biggest file
function bestMedia(list) {
  const streams = list.filter(x => x.kind !== "Video file");
  const master = streams.find(x => /master|playlist|manifest/i.test(x.url)) || streams[streams.length - 1];
  if (master) return master;
  return list.slice().sort((a, b) => (b.size || 0) - (a.size || 0))[0];
}
// Quality, bitrate and length of a found stream/video - read by the UDM app (with this site's login + page)
const infoCache = new Map();
async function mediaInfo(url, page) {
  const hit = infoCache.get(url);
  if (hit && Date.now() - hit.t < 600000) return hit.info;
  const info = await VG.call("/api/stream-info", {
    url, referer: page || "", headers: { Cookie: await cookieHeader(url), user_agent: navigator.userAgent },
  }, 40000);
  if (!info.error) infoCache.set(url, { t: Date.now(), info });
  return info;
}

// IDM-style "Download this video" panel: the qualities you can download for a video on the page
function withTimeout(p, ms) { return Promise.race([p, new Promise((_, no) => setTimeout(() => no(new Error("timeout")), ms))]); }
async function videoOptions(tabId, msg) {
  const page = msg.page || "";
  if (!(await appIsOnline())) return { offline: true };
  const list = (await loadMedia(tabId)).filter(m => /HLS|DASH|Video|stream|file/i.test(m.kind || "") || /\.(m3u8|mpd|mp4|webm|mov|m4v)(\?|$)/i.test(m.url));
  const cands = [];
  const src = msg.src || "";
  if (/^https?:/i.test(src) && !list.some(m => m.url === src)) cands.push({ url: src, page, kind: "Video file" });
  // streams first (a playlist with every quality is the best source), then files; newest first
  const rank = m => /master|playlist|manifest|\.mpd/i.test(m.url) ? 0 : /HLS|DASH/i.test(m.kind || "") ? 1 : 2;
  cands.push(...list.slice().sort((a, b) => rank(a) - rank(b)));
  const options = [];
  const seen = new Set();
  const infos = await Promise.all(cands.slice(0, 4).map(m =>
    withTimeout(mediaInfo(m.url, m.page || page), 30000).then(i => [m, i], () => [m, null])));
  const parts = new Set();
  for (const [, i] of infos) for (const u of ((i && i.parts) || [])) parts.add(u.split("?")[0]);
  for (const [m, i] of infos) {
    if (!i || i.error || parts.has(m.url.split("?")[0])) continue;      // a single quality of a stream already listed
    const vs = i.variants || [];
    if (!vs.length) {
      if (!seen.has("best")) { seen.add("best"); options.push({ label: "Best quality", sub: i.kind || m.kind || "", url: m.url, quality: "best", via: "media", live: i.live, duration: i.duration }); }
      continue;
    }
    for (const v of vs) {
      if (seen.has(v.height)) continue;
      seen.add(v.height);
      options.push({ label: v.height + "p" + (v.fps > 31 ? Math.round(v.fps) : ""), sub: v.bandwidth ? (v.bandwidth >= 1e6 ? (v.bandwidth / 1e6).toFixed(1) + " Mbps" : Math.round(v.bandwidth / 1e3) + " kbps") : "",
                     url: m.url, quality: String(v.height), via: "media", height: v.height, live: i.live, duration: i.duration });
    }
  }
  let via = "media";
  if (!options.length && /^https?:/i.test(page) && !VG.isBlocked(page)) {
    // nothing found in the page's traffic: ask UDM's video engine about the page itself (it knows many sites)
    try {
      const info = await withTimeout(VG.call("/api/info", { url: VG.cleanUrl(page), cookies: (await VG.getSettings()).cookies }, 45000), 45000);
      via = "page";
      const hs = info.heights || [];
      if (hs.length) for (const h of hs) options.push({ label: h + "p", sub: "", url: page, quality: String(h), via: "page", height: h, duration: info.duration });
      else options.push({ label: "Best quality", sub: info.platform || "", url: page, quality: "best", via: "page", duration: info.duration });
      if (info.title) msg.name = msg.name || info.title;
    } catch (e) { return { options: [], error: e.message || String(e) }; }
  }
  options.sort((a, b) => (b.height || 0) - (a.height || 0));
  return { options, name: msg.name || "", via };
}

async function videoDownload(tabId, msg) {
  const o = msg.option || {};
  const name = msg.name || "";
  const opts = { title: name, filename: name, quality: o.quality || "best", mode: msg.audio ? "audio" : "video" };
  if (msg.audio) opts.audio_format = "mp3";
  if (o.via === "page") return startDownload(o.url, Object.assign(opts, { referer: "" }), "page");
  const list = await loadMedia(tabId);
  const item = Object.assign({ url: o.url, page: msg.page || "", title: name }, list.find(x => x.url === o.url) || {});
  return downloadMedia(item, opts, "page");
}

// The video's name (and what's playing) as shown on the page
async function pageVideo(tabId) {
  if (!api.scripting) return {};
  try {
    const [r] = await api.scripting.executeScript({ target: { tabId }, func: () => {
      const meta = n => (document.querySelector(`meta[property="${n}"],meta[name="${n}"]`) || {}).content || "";
      const vids = [...document.querySelectorAll("video")]
        .sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight);
      const v = vids[0];
      const fromVideo = v ? (v.getAttribute("title") || v.getAttribute("aria-label") || v.dataset.title || "") : "";
      const h1 = ((document.querySelector("h1") || {}).innerText || "").trim();
      return { videoTitle: fromVideo.trim(), og: meta("og:title").trim() || meta("twitter:title").trim(),
               h1: h1.length < 200 ? h1 : "", title: document.title || "",
               duration: v && isFinite(v.duration) ? v.duration : 0,
               width: v ? v.videoWidth : 0, height: v ? v.videoHeight : 0 };
    } });
    const p = (r && r.result) || {};
    const site = (t) => t.replace(/\s+[-|–—:]\s+[^-|–—:]{2,40}$/, "").trim();   // drop " - SiteName"
    p.name = p.videoTitle || p.og || p.h1 || site(p.title || "");
    return p;
  } catch (e) { return {}; }
}

async function downloadMedia(item, opts = {}, source = "popup") {
  const name = (opts.filename || item.title || "").replace(/[\\/:*?"<>|]/g, "_").slice(0, 100);
  return startDownload(item.url, Object.assign({ referer: item.page, filename: name, title: item.title }, opts), source);
}

// ---------- IDM-style: any file link / take over browser downloads ----------
async function cookieHeader(url) {
  try {
    if (!api.cookies) return "";
    const list = await api.cookies.getAll({ url });
    return list.map(c => `${c.name}=${c.value}`).join("; ");
  } catch (e) { return ""; }
}
async function fetchFile(url, opts = {}, source = "extension") {
  const s = await VG.getSettings();
  const body = {
    url, referer: opts.referer || "", filename: opts.filename || "", source,
    headers: { Cookie: await cookieHeader(url), user_agent: navigator.userAgent },
  };
  const r = await VG.call("/api/fetch", body, 30000);
  if (r.refreshed) {             // this was the fresh link for a download whose link had expired
    notifyBasic("vg-ref-" + r.job_id, "🔄 Download link refreshed", "Continuing " + (r.title || "your download") + " from where it stopped.");
    await saveJob({ job_id: r.job_id, url, title: r.title || "", mode: "file", source, status: "starting", ts: Date.now(), notified: false, fallback: false });
    watch(r.job_id);
    logTakeover({ name: r.title || url, taken: true, why: "new link for an expired download – continuing it" });
    return { job_id: r.job_id, refreshed: true };
  }
  const job = { job_id: r.job_id, url, site: hostOf(url), title: opts.filename || url.split("?")[0].split("/").pop(),
                mode: "file", source, status: "starting", percent: 0, ts: Date.now(), notified: false,
                fallback: !!opts.fallback };
  await saveJob(job);
  watch(job.job_id);
  if (s.notify_start) notifyBasic("vg-start-" + job.job_id, "⬇️ Download started", job.title || url);
  updateBadge();
  return job;
}

let appOnline = false, appCheckedAt = 0;
async function appIsOnline() {
  // remember "running" for 15 s, but re-check quickly when it wasn't running
  if (Date.now() - appCheckedAt < (appOnline ? 15000 : 3000)) return appOnline;
  try {
    const p = await VG.call("/api/ping", undefined, 1500); appOnline = true;
    reloadIfAppHasNewer(p.addon_version);
  } catch (e) { appOnline = false; }
  appCheckedAt = Date.now();
  return appOnline;
}

// After UDM updates, its add-on folder has newer files: a manually installed add-on reloads itself from them
// (once per version). Store installs and the signed Firefox add-on update through their store instead.
function newerVersion(a, b) {
  const x = String(a || "").split(".").map(Number), y = String(b || "").split(".").map(Number);
  for (let i = 0; i < 4; i++) { if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); }
  return false;
}
async function reloadIfAppHasNewer(appVersion) {
  try {
    const mine = api.runtime.getManifest().version;
    if (!appVersion || !newerVersion(appVersion, mine)) return;
    const self = api.management && api.management.getSelf ? await api.management.getSelf() : null;
    if (!self || self.installType !== "development") return;        // only unpacked (manual) installs
    const { reloaded_for } = await api.storage.local.get("reloaded_for");
    if (reloaded_for === appVersion) return;                          // tried already: don't loop
    await api.storage.local.set({ reloaded_for: appVersion });
    console.log("UDM: newer add-on files from the app (" + appVersion + "), reloading");
    setTimeout(() => api.runtime.reload(), 300);
  } catch (e) {}
}

// ---------- the add-on's own updates (Settings → "Add-on updates") ----------
// Manual installs ("Load unpacked" / temporary): the UDM app downloads the new add-on from GitHub into the
// add-on folder, then the add-on reloads itself from it. Store installs ask their store for the update.
const IS_FIREFOX = !!api.runtime.getURL("").startsWith("moz-extension:");
async function installType() {
  try { return (await api.management.getSelf()).installType; } catch (e) { return "unknown"; }
}
async function addonCheck(force) {
  const mine = api.runtime.getManifest().version;
  const out = { current: mine, install: await installType(), browser: IS_FIREFOX ? "firefox" : "chrome" };
  try {
    const r = await VG.call(`/api/addon-update?browser=${out.browser}&current=${encodeURIComponent(mine)}${force ? "&force=1" : ""}`, undefined, 20000);
    Object.assign(out, { latest: r.latest, newer: !!r.newer, folder: r.folder, page: r.url });
  } catch (e) {
    out.problem = e.offline ? "Start the UDM app to check for add-on updates." : e.message;
  }
  out.ts = Date.now();
  await api.storage.local.set({ addon_update: out });
  return out;
}
async function addonUpdate() {
  const mine = api.runtime.getManifest().version;
  const install = await installType();
  if (install !== "development" && api.runtime.requestUpdateCheck) {
    // installed from a store: the store delivers it (after the store has approved the new version)
    let r;
    try { r = await api.runtime.requestUpdateCheck(); } catch (e) { r = { status: "error", message: e.message }; }
    const status = Array.isArray(r) ? r[0] : (r && r.status);
    if (status === "update_available") { setTimeout(() => api.runtime.reload(), 500); return { reloading: true }; }
    return { store: true, status,
             message: status === "throttled" ? "Asked too often – try again in a few minutes."
               : "Your store doesn't have the new version yet (it's still being reviewed). It arrives by itself once approved." };
  }
  const browser = IS_FIREFOX ? "firefox" : "chrome";
  const r = await VG.call("/api/addon-update", { browser, current: mine }, 180000);
  if (!r.updated) return { upToDate: true, latest: r.latest };
  await api.storage.local.set({ addon_updated_to: { version: r.version, folder: r.folder, from: mine, ts: Date.now() } });
  setTimeout(() => api.runtime.reload(), 400);
  return { reloading: true, version: r.version };
}
// after reloading: did the new version load? (it doesn't when the add-on was loaded from another folder)
(async () => {
  try {
    const { addon_updated_to: u } = await api.storage.local.get("addon_updated_to");
    if (!u) return;
    const mine = api.runtime.getManifest().version;
    if (mine === u.version) {
      await api.storage.local.set({ addon_update_result: { ok: true, version: mine, ts: Date.now() }, addon_update: null });
      notifyBasic("vg-addon-updated", "✅ UDM add-on updated", "Now version " + mine + ".");
    } else if (Date.now() - u.ts < 120000) {
      await api.storage.local.set({ addon_update_result: { ok: false, version: u.version, folder: u.folder, ts: Date.now() } });
    }
    await api.storage.local.remove("addon_updated_to");
  } catch (e) {}
})();
// look for a new add-on version once a day and show it on the icon
async function addonDailyCheck() {
  const { addon_update: a } = await api.storage.local.get("addon_update");
  if (a && a.ts && Date.now() - a.ts < 86400000) return;
  if (!(await appIsOnline())) return;
  const r = await addonCheck(false);
  if (r.newer) notifyBasic("vg-addon-new", "⬆️ New UDM add-on " + r.latest, "Open UDM → Settings → Update add-on (no reinstalling needed).");
}
setTimeout(addonDailyCheck, 20000);
setInterval(addonDailyCheck, 3 * 3600 * 1000);

// ---------- take over browser downloads, like IDM ----------
const handedOver = new Set();          // links we gave back to the browser (don't take them again)
const SKIP_DEFAULT = "";   // every file type goes to UDM (a skip list can still be set in storage as catch_skip)
const seenDownloads = new Set();     // download ids already looked at (both catch paths below use this)

async function logTakeover(entry) {
  try {
    const r = await api.storage.local.get("takeover_log");
    const list = [Object.assign({ ts: Date.now() }, entry)].concat(r.takeover_log || []).slice(0, 8);
    await api.storage.local.set({ takeover_log: list });
  } catch (e) {}
}

function decide(s, name, mime, url) {
  if (!s.catch_downloads) return "switched off in Settings";
  if (!/^https?:/i.test(url)) return url.startsWith("blob:") || url.startsWith("data:")
    ? "made by the web page itself (blob) – only the browser can save it" : "not a web link";
  if (VG.isBlocked(url)) return "not supported in this edition";
  const ext = ((name || "").match(/\.([a-z0-9]{1,8})$/i) || [])[1];
  const e = (ext || "").toLowerCase();
  if ((s.catch_mode || "all") === "types") {
    const types = (s.catch_types || "").toLowerCase().split(/[\s,]+/).filter(Boolean);
    return (types.includes("*") || (e && types.includes(e))) ? null : `.${e || "?"} isn't in your list of file types`;
  }
  const skip = (s.catch_skip ?? SKIP_DEFAULT).toLowerCase().split(/[\s,]+/).filter(Boolean);
  if (e && skip.includes(e)) return `.${e} files are left to the browser (your skip list)`;
  return null;   // take it - every kind of file
}

let toldNotRunning = 0;
async function handleBrowserDownload(item, name) {
  const url = item.finalUrl || item.url || "";
  if (seenDownloads.has(item.id)) return false;
  seenDownloads.add(item.id);
  if (handedOver.has(url) || (item.byExtensionId && item.byExtensionId === api.runtime.id)) return false;
  const s = await VG.getSettings();
  const why = decide(s, name, item.mime, url);
  if (why) { if (s.catch_downloads) logTakeover({ name: name || url, taken: false, why }); return false; }
  appCheckedAt = 0;                       // always ask the app fresh for a real download
  if (!(await appIsOnline())) {
    logTakeover({ name, taken: false, why: "the UDM app isn't running" });
    if (Date.now() - toldNotRunning > 10 * 60000) {      // say it, at most every 10 minutes
      toldNotRunning = Date.now();
      notifyBasic("vg-notrunning", "UDM isn't running",
        `Your browser is downloading ${name || "this file"} itself. Open UDM to have downloads go to UDM.`);
    }
    return false;
  }
  try { await api.downloads.cancel(item.id); } catch (e) {}
  api.downloads.erase({ id: item.id }).catch(() => {});
  try {
    await fetchFile(url, { referer: item.referrer || "", filename: name || "", fallback: true }, "catch");
    logTakeover({ name, taken: true });
  } catch (e) {
    giveBackToBrowser(url, name, e.message);
  }
  return true;
}

function giveBackToBrowser(url, name, reason) {
  handedOver.add(url);
  setTimeout(() => handedOver.delete(url), 120000);
  api.downloads.download({ url, conflictAction: "uniquify" }).catch(() => {});
  logTakeover({ name: name || url, taken: false, why: "UDM couldn't download it, so the browser did: " + (reason || "").split("\n")[0] });
  notifyBasic("vg-back-" + Date.now(), "Downloading in the browser instead", (name || url) + " – UDM couldn't get this one, so your browser is downloading it.");
}

if (api.downloads && api.downloads.onDeterminingFilename) {
  // Chrome, Edge, Brave, Opera: decide once the browser knows the real file name (even for links like /download?id=1)
  api.downloads.onDeterminingFilename.addListener((item, suggest) => {
    const name = (item.filename || "").split(/[\\/]/).pop();
    handleBrowserDownload(item, name).catch(() => {}).finally(() => { try { suggest(); } catch (e) {} });
    return true;   // we answer asynchronously
  });
  // Safety net: if that step was missed (e.g. the add-on was just waking up), catch the download a moment later
  api.downloads.onCreated.addListener((item) => {
    if (!/^https?:/i.test(item.finalUrl || item.url || "")) return;
    setTimeout(async () => {
      if (seenDownloads.has(item.id)) return;
      const [now] = await api.downloads.search({ id: item.id }).catch(() => []);
      if (!now || now.state !== "in_progress") return;           // finished, cancelled or already taken
      // only the real file name; if the browser doesn't know it yet, UDM gets it from the website
      handleBrowserDownload(now, (now.filename || "").split(/[\\/]/).pop()).catch(() => {});
    }, 1000);
  });
} else if (api.downloads) {
  // Firefox: the file name is already known when the download starts
  api.downloads.onCreated.addListener((item) => {
    const name = (item.filename || "").split(/[\\/]/).pop() || decodeURIComponent((item.url || "").split("?")[0].split("/").pop() || "");
    handleBrowserDownload(item, name).catch(() => {});
  });
} else if (api.webRequest && api.webRequest.onHeadersReceived && /Android/i.test(navigator.userAgent)) {
  // Firefox for Android has no downloads API: recognise a download by its answer from the website
  // ("save as file", or a file type a browser can't show) and hand it to the UDM phone app instead.
  const FILE_TYPES = /^(application\/(octet-stream|zip|x-zip-compressed|x-7z-compressed|x-rar-compressed|vnd\.rar|pdf|vnd\.android\.package-archive|x-msdownload|x-msi|x-iso9660-image|x-apple-diskimage|gzip|x-gzip|x-tar|x-bzip2|epub\+zip|vnd\.openxmlformats[^ ;]*|msword|vnd\.ms-[^ ;]*)|audio\/[^ ;]+)$/i;
  const nameFrom = (cd, url) => {
    const star = /filename\*\s*=\s*[^']*''([^;]+)/i.exec(cd || "");
    if (star) { try { return decodeURIComponent(star[1].trim().replace(/"/g, "")); } catch (e) {} }
    const plain = /filename\s*=\s*"?([^";]+)"?/i.exec(cd || "");
    if (plain) return plain[1].trim();
    try { return decodeURIComponent(url.split("?")[0].split("/").pop() || ""); } catch (e) { return ""; }
  };
  api.webRequest.onHeadersReceived.addListener(async (d) => {
    if (d.method !== "GET" || d.statusCode < 200 || d.statusCode >= 300 || d.url.startsWith(VG.BASE)) return {};
    if (!/^https?:/i.test(d.url) || handedOver.has(d.url)) return {};
    const h = {};
    for (const x of d.responseHeaders || []) h[x.name.toLowerCase()] = x.value || "";
    const cd = h["content-disposition"] || "";
    const ct = (h["content-type"] || "").split(";")[0].trim();
    if (!/^\s*attachment/i.test(cd) && !FILE_TYPES.test(ct)) return {};
    const name = nameFrom(cd, d.url);
    const s = await VG.getSettings();
    const why = decide(s, name, ct, d.url);
    if (why) { if (s.catch_downloads) logTakeover({ name: name || d.url, taken: false, why }); return {}; }
    appCheckedAt = 0;
    if (!(await appIsOnline())) {
      logTakeover({ name, taken: false, why: "the UDM app isn't running" });
      return {};                                     // Firefox downloads it itself
    }
    try {
      await fetchFile(d.url, { referer: d.originUrl || d.documentUrl || "", filename: name || "" }, "catch");
      logTakeover({ name, taken: true });
      notifyBasic("vg-caught-" + Date.now(), "⬇️ Downloading in UDM", name || d.url);
      return { cancel: true };
    } catch (e) {
      return {};
    }
  }, { urls: ["<all_urls>"], types: ["main_frame", "sub_frame"] }, ["blocking", "responseHeaders"]);
}

// ---------- messages from content scripts and popup ----------
async function handle(msg, sender) {
  switch (msg.type) {
    case "addonCheck":  return addonCheck(!!msg.force);
    case "addonUpdate": return addonUpdate();
    case "ping":       { const p = await VG.call("/api/ping", undefined, 3000); hello(); return p; }
    case "appJobs":    return VG.call("/api/jobs", undefined, 5000);
    case "jobAction": {
      const id = encodeURIComponent(msg.job_id);
      const path = { cancel: "/api/cancel/" + id, retry: "/api/retry/" + id, remove: "/api/remove/" + id,
                     pause: "/api/pause/" + id, resume: "/api/resume/" + id,
                     open: "/api/open-file", reveal: "/api/open-folder" }[msg.action];
      if (!path) throw new Error("Unknown action");
      const r = await VG.call(path, { job_id: msg.job_id }, 8000);
      if (msg.action === "retry" && r.job_id) { await saveJob({ job_id: r.job_id, status: "starting", ts: Date.now(), notified: false }); watch(r.job_id); }
      return r;
    }
    case "fetchFile":  return fetchFile(msg.url, msg.opts || {}, msg.source || "extension");
    case "openManager": {
      if (await showInDesktop({ view: "manager" })) return { ok: true, desktop: true };
      const online = await appIsOnline().catch(() => false);
      await api.tabs.create({ url: online || await VG.call("/api/ping", undefined, 1500).then(() => true, () => false)
        ? VG.BASE + "/manager" : api.runtime.getURL("popup.html?full=1") });
      return { ok: true };
    }
    case "openRefresh": {
      if (await showInDesktop({ view: "refresh", job_id: msg.job_id })) return { ok: true, desktop: true };
      await api.tabs.create({ url: VG.BASE + "/manager?refresh=" + encodeURIComponent(msg.job_id) });
      return { ok: true };
    }
    case "takeoverLog": { const r = await api.storage.local.get("takeover_log"); return { log: r.takeover_log || [], online: await appIsOnline() }; }
    case "applyDock":  await applyDock(); return { ok: true };
    case "testNotify": await notifyBasic("vg-test-" + Date.now(), "🔔 UDM notifications work", "You'll see one when downloads start and finish."); return { ok: true };
    case "info":       return VG.call("/api/info", { url: msg.as_list ? msg.url : VG.cleanUrl(msg.url), as_list: !!msg.as_list,
                                                    cookies: (await VG.getSettings()).cookies }, 180000);
    case "downloadList": {   // a playlist / Pinterest board: the ticked items, in a folder named after it
      const s = await VG.getSettings();
      const r = await VG.call("/api/download-list", {
        title: msg.list.title, kind: msg.list.kind, items: msg.items, numbered: !!msg.numbered,
        mode: s.mode, quality: s.quality, audio_format: s.audio_format, mac_compat: s.mac_compat,
        cookies: s.cookies, source: "extension" }, 30000);
      for (const id of r.job_ids || []) {
        const it = msg.items[(r.job_ids || []).indexOf(id)] || {};
        await saveJob({ job_id: id, url: it.url, site: VG.siteOf(it.url) || hostOf(it.url), title: it.title || msg.list.title,
                        mode: s.mode, quality: s.quality, source: "popup", status: "starting", percent: 0, ts: Date.now(), notified: true });
        watch(id);
      }
      if (s.notify_start) notifyBasic("vg-list-" + Date.now(), "⬇️ Downloading " + (r.job_ids || []).length + " items", msg.list.title);
      updateBadge();
      return r;
    }
    case "download":   return startDownload(msg.url, msg.opts || {}, msg.source || "page");
    case "progress":   return progress(msg.job_id);
    case "jobs":       return { jobs: await refreshUnfinished() };
    case "clearJobs": {
      const jobs = (await getJobs()).filter(j => j.status !== "done" && j.status !== "error");
      await api.storage.local.set({ jobs });
      try { await VG.call("/api/clear-history", {}, 5000); } catch (e) {}
      return { jobs };
    }
    case "media": {
      const list = await loadMedia(msg.tabId);
      return { media: list, best: list.length ? bestMedia(list).url : null };
    }
    case "mediaInfo":  return mediaInfo(msg.url, msg.page || "");
    case "videoOptions":  return videoOptions(sender.tab ? sender.tab.id : msg.tabId, msg);
    case "videoDownload": return videoDownload(sender.tab ? sender.tab.id : msg.tabId, msg);
    case "pageVideo":  return pageVideo(msg.tabId);
    case "downloadMedia": {
      const list = await loadMedia(msg.tabId);
      const item = Object.assign({ url: msg.url, page: msg.page || "", title: msg.title || "" },
                                 list.find(x => x.url === msg.url) || {});
      return downloadMedia(item, msg.opts || {}, "popup");
    }
    case "reveal":     return VG.call("/api/open-folder", { job_id: msg.job_id || "" }, 8000);
    case "openApp": {
      if (await showInDesktop(msg.hash === "phone" ? { view: "phone" }
          : msg.url ? { view: "video", url: msg.url, referer: msg.referer || "", name: msg.name || "" } : {}))
        return { ok: true, desktop: true };
      const q = new URLSearchParams();
      if (msg.url) q.set("url", msg.url);
      if (msg.referer) q.set("referer", msg.referer);
      if (msg.name) q.set("name", msg.name);
      await api.tabs.create({ url: VG.BASE + "/" + (q.toString() ? "?" + q : "") + (msg.hash ? "#" + msg.hash : "") });
      return { ok: true };
    }
    default:           throw new Error("Unknown request");
  }
}

// When the native UDM desktop app is running, open its own window instead of a browser tab
async function showInDesktop(payload) {
  try {
    const d = await VG.call("/api/desktop", undefined, 1500);
    if (!d || !d.desktop) return false;
    await VG.call("/api/show-window", payload || {}, 4000);
    return true;
  } catch (e) { return false; }
}

api.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  handle(msg, sender).then(
    r => sendResponse(r || { ok: true }),
    e => sendResponse({ error: e.message || String(e), offline: !!e.offline })
  );
  return true; // async response
});

// ---------- right-click menu ----------
function setupMenus() {
  if (!api.contextMenus) return;
  api.contextMenus.removeAll(() => {
    const ctx = ["link", "page", "video", "image"];
    api.contextMenus.create({ id: "vg-video", title: "Download video with UDM", contexts: ctx });
    api.contextMenus.create({ id: "vg-audio", title: "Download audio (MP3) with UDM", contexts: ctx });
    api.contextMenus.create({ id: "vg-open", title: "Open in UDM (choose quality)…", contexts: ctx });
    api.contextMenus.create({ id: "vg-link", title: "Download link with UDM (fast)", contexts: ["link"] });
    api.contextMenus.create({ id: "vg-mgr", title: "UDM Download Manager", contexts: ["action"] });
  });
}
api.runtime.onInstalled.addListener(setupMenus);
if (api.runtime.onStartup) api.runtime.onStartup.addListener(setupMenus);

api.contextMenus && api.contextMenus.onClicked.addListener(async (info, tab) => {
  // Prefer a link to a post/video; otherwise the page itself
  if (info.menuItemId === "vg-mgr") { handle({ type: "openManager" }); return; }
  if (info.menuItemId === "vg-link") {
    try { await fetchFile(info.linkUrl, { referer: info.pageUrl || "" }, "menu"); }
    catch (e) { notifyBasic("vg-err-" + Date.now(), e.offline ? "UDM isn't running" : "UDM", e.offline ? "Start UDM on your computer, then try again." : e.message); }
    return;
  }
  let url = info.linkUrl && (VG.siteOf(info.linkUrl) || !VG.siteOf(info.pageUrl || "")) ? info.linkUrl : (info.pageUrl || info.linkUrl);
  if (!url) return;
  try {
    if (info.menuItemId === "vg-open") {
      const found = tab && !VG.siteOf(url) ? await loadMedia(tab.id) : [];
      const q = new URLSearchParams();
      if (found.length && (!info.linkUrl || url === info.pageUrl)) {
        const b = bestMedia(found); q.set("url", b.url); q.set("referer", b.page); q.set("name", b.title || "");
      } else q.set("url", VG.cleanUrl(url));
      if (await showInDesktop({ view: "video", url: q.get("url"), referer: q.get("referer") || "", name: q.get("name") || "" })) return;
      await api.tabs.create({ url: VG.BASE + "/?" + q });
      return;
    }
    const opts = info.menuItemId === "vg-audio" ? { mode: "audio", audio_format: "mp3" } : { mode: "video" };
    const found = tab && !VG.siteOf(url) ? await loadMedia(tab.id) : [];
    if (found.length && (!info.linkUrl || url === info.pageUrl)) {
      await downloadMedia(bestMedia(found), opts, "menu");      // streamed / blob video on this page
    } else {
      await startDownload(url, opts, "menu");
    }

  } catch (e) {
    if (api.notifications) {
      api.notifications.create("vg-err-" + Date.now(), {
        type: "basic", iconUrl: api.runtime.getURL("icons/128.png"),
        title: e.offline ? "UDM app isn't running" : "UDM",
        message: e.offline ? "Start UDM on your computer, then try again." : (e.message || String(e)).slice(0, 180),
      });
    }
  }
});

// Clicking a "Download finished" notification shows the file; its buttons open / reveal it
const jobOf = id => /^vg-[0-9a-f]{6,}$/.test(id) ? id.slice(3) : null;
api.notifications && api.notifications.onClicked.addListener(id => {
  const j = jobOf(id);
  if (j) VG.call("/api/open-folder", { job_id: j }, 8000).catch(() => {});
  api.notifications.clear(id);
});
api.notifications && api.notifications.onButtonClicked && api.notifications.onButtonClicked.addListener((id, i) => {
  const j = jobOf(id);
  if (j) VG.call(i === 0 ? "/api/open-file" : "/api/open-folder", { job_id: j }, 8000).catch(() => {});
  api.notifications.clear(id);
});

// ---------- tell the app the add-on is here (so the app can show "Add-on installed ✓") ----------
function browserName() {
  const u = navigator.userAgent;
  return /Firefox\//.test(u) ? "Firefox" : /Edg\//.test(u) ? "Edge" : /OPR\//.test(u) ? "Opera" : "Chrome/Brave";
}
function hello() {
  const m = api.runtime.getManifest();
  VG.call("/api/extension-hello", { version: VG.VERSION_LABEL, browser: browserName() }, 3000).catch(() => {});
}

// ---------- docking: open in the side panel (Chrome/Edge) or sidebar (Firefox) ----------
async function applyDock() {
  const dock = !!(await VG.getSettings()).dock;
  try {
    if (api.sidePanel && api.sidePanel.setPanelBehavior) {
      await api.sidePanel.setPanelBehavior({ openPanelOnActionClick: dock });
      await api.action.setPopup({ popup: dock ? "" : "popup.html" });
    } else if (api.sidebarAction) {                       // Firefox
      await api.action.setPopup({ popup: dock ? "" : "popup.html" });
    }
  } catch (e) {}
}
api.action.onClicked && api.action.onClicked.addListener(() => {
  // only fires when there's no popup, i.e. "dock" is on (Firefox needs this to toggle its sidebar)
  if (api.sidebarAction && api.sidebarAction.toggle) api.sidebarAction.toggle();
});

// ---------- first install: say hello, show the welcome page, open UDM ----------
api.runtime.onInstalled.addListener(async (d) => {
  hello();
  await applyDock();
  updateBadge();
  if (d.reason === "install") {
    await api.tabs.create({ url: api.runtime.getURL("welcome.html") });
  }
});
api.runtime.onStartup && api.runtime.onStartup.addListener(() => { hello(); applyDock(); updateBadge(); });

// ---------- keyboard shortcut: download the video on this page ----------
api.commands && api.commands.onCommand.addListener(async (cmd) => {
  if (cmd !== "download-current") return;
  const [tab] = await api.tabs.query({ active: true, lastFocusedWindow: true });
  if (!tab || !/^https?:/.test(tab.url || "")) return;
  try {
    const found = !VG.siteOf(tab.url) ? await loadMedia(tab.id) : [];
    if (found.length) await downloadMedia(bestMedia(found), {}, "shortcut");
    else await startDownload(tab.url, { title: tab.title }, "shortcut");
  } catch (e) {
    notifyBasic("vg-err-" + Date.now(), e.offline ? "UDM app isn't running" : "UDM",
      e.offline ? "Start UDM on your computer, then try again." : e.message);
  }
});
