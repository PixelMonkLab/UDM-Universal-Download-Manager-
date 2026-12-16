/* UDM – IDM-style "Download this video" panel on videos on any website (also inside embedded players) */
(() => {
  if (window.__udmVideoPanel) return;
  window.__udmVideoPanel = true;
  const api = VG.api;
  if (VG.siteOf(location.href)) return;          // YouTube / Instagram / Pinterest have UDM's own button

  const MIN_W = 240, MIN_H = 135;                 // ignore small previews and ads
  let settings = Object.assign({}, VG.DEFAULTS);
  VG.getSettings().then(s => { settings = s; });
  api.storage.onChanged.addListener(ch => {
    if (ch.settings) { settings = Object.assign({}, VG.DEFAULTS, ch.settings.newValue); if (!panelOn()) hide(true); }
  });

  const panelOn = () => settings.video_panel !== false && VG.buttonsOn(settings);

  // ---------- the panel (in its own shadow DOM so the website's styles can't touch it) ----------
  const CSS = `
    :host { all: initial; }
    * { box-sizing: border-box; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; }
    .box { position: fixed; z-index: 2147483647; display: none; flex-direction: column; align-items: flex-end; gap: 6px; }
    .box.show { display: flex; }
    .bar { display: flex; align-items: center; gap: 2px; background: rgba(18,22,30,.92); border: 1px solid rgba(255,255,255,.14);
      border-radius: 10px; padding: 3px; box-shadow: 0 4px 18px rgba(0,0,0,.45); }
    .dl { display: flex; align-items: center; gap: 7px; border: none; cursor: pointer; color: #fff; background: #1a8cff;
      padding: 7px 12px; border-radius: 8px; font-size: 13px; font-weight: 600; white-space: nowrap; }
    .dl:hover { background: #0f74d6; }
    .dl .logo { width: 16px; height: 16px; border-radius: 4px; }
    .x { border: none; background: transparent; color: #aab3c2; cursor: pointer; font-size: 15px; padding: 4px 8px; border-radius: 6px; }
    .x:hover { color: #fff; background: rgba(255,255,255,.1); }
    .menu { background: #181b22; color: #e9ecf1; border: 1px solid #2a2f3a; border-radius: 12px; padding: 6px; width: 270px;
      box-shadow: 0 10px 30px rgba(0,0,0,.5); font-size: 13px; display: none; max-height: 60vh; overflow: auto; }
    .menu.open { display: block; }
    .menu h4 { margin: 4px 8px 2px; font-size: 11px; color: #9aa3b2; font-weight: 600; text-transform: uppercase; letter-spacing: .04em; }
    .name { margin: 0 8px 6px; font-weight: 600; font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .item { display: flex; justify-content: space-between; align-items: center; width: 100%; text-align: left; background: transparent;
      color: #e9ecf1; border: none; padding: 9px 10px; border-radius: 8px; cursor: pointer; font-size: 14px; }
    .item:hover { background: #262a35; }
    .item small { color: #9aa3b2; font-size: 12px; }
    .item.best span::after { content: "  ★"; color: #ffcc4d; font-size: 12px; }
    .sep { height: 1px; background: #2a2f3a; margin: 5px 4px; }
    .msg { padding: 8px 10px; line-height: 1.45; color: #cfd6e2; }
    .msg.err { color: #ff8a8a; }
    .msg.ok { color: #6fdc97; }
    .spin { display: inline-block; width: 12px; height: 12px; border: 2px solid #4a5263; border-top-color: #1a8cff; border-radius: 50%;
      animation: r .8s linear infinite; margin-right: 8px; vertical-align: -2px; }
    @keyframes r { to { transform: rotate(360deg); } }
  `;
  const host = document.createElement("div");
  host.id = "udm-video-panel";
  const root = host.attachShadow({ mode: "open" });
  const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
  const style = el("style"); style.textContent = CSS;
  const box = el("div", "box");
  const bar = el("div", "bar");
  const dl = el("button", "dl");
  const logo = el("img", "logo"); logo.src = api.runtime.getURL("icons/32.png"); logo.alt = "";
  dl.append(logo, el("span", "", "Download this video"));
  dl.title = "Download with UDM";
  const x = el("button", "x", "✕"); x.title = "Hide or turn off this button";
  bar.append(dl, x);
  const menu = el("div", "menu");
  box.append(bar, menu);
  root.append(style, box);

  let video = null;            // the video the panel belongs to
  let hideTimer = null;
  let menuOpen = false;
  const dismissed = new WeakSet();
  let options = null;          // last result for this video
  let optionsFor = "";

  function attach() {
    const fs = document.fullscreenElement || document.webkitFullscreenElement;
    // a fullscreen player wrapper can hold the panel; a bare <video> in fullscreen can't show anything on top
    const parent = fs && !(fs instanceof HTMLVideoElement) ? fs : document.documentElement;
    if (host.parentNode !== parent) parent.appendChild(host);
  }
  function big(v) {
    const r = v.getBoundingClientRect();
    return r.width >= MIN_W && r.height >= MIN_H && r.bottom > 0 && r.right > 0 &&
      r.top < innerHeight && r.left < innerWidth && getComputedStyle(v).visibility !== "hidden";
  }
  function place() {
    if (!video || !box.classList.contains("show")) return;
    if (!video.isConnected || !big(video)) { hide(true); return; }
    const r = video.getBoundingClientRect();
    const w = box.offsetWidth || 220;
    box.style.top = Math.max(4, r.top + 10) + "px";
    box.style.left = Math.max(4, Math.min(r.right - w - 10, innerWidth - w - 4)) + "px";
    requestAnimationFrame(place);
  }
  function show(v) {
    if (!panelOn() || dismissed.has(v) || !big(v)) return;
    if (video !== v) { video = v; closeMenu(); }
    attach();
    box.classList.add("show");
    requestAnimationFrame(place);
    clearTimeout(hideTimer);
  }
  function hideSoon(ms = 2500) {
    clearTimeout(hideTimer);
    hideTimer = setTimeout(() => { if (!menuOpen) hide(); }, ms);
  }
  function hide(now) {
    box.classList.remove("show");
    if (now) closeMenu();
  }

  // ---------- when to show: a video starts playing, or the pointer is over a video ----------
  document.addEventListener("play", e => {
    const v = e.target;
    if (v instanceof HTMLVideoElement) { show(v); hideSoon(5000); }
  }, true);
  let raf = 0, lastX = 0, lastY = 0;
  document.addEventListener("mousemove", e => {
    lastX = e.clientX; lastY = e.clientY;
    if (raf) return;
    raf = requestAnimationFrame(() => {
      raf = 0;
      if (!panelOn()) return;
      // players often cover the video with their own controls, so compare positions instead of hover targets
      for (const v of document.querySelectorAll("video")) {
        const r = v.getBoundingClientRect();
        if (lastX >= r.left && lastX <= r.right && lastY >= r.top && lastY <= r.bottom && big(v)) {
          show(v); hideSoon(3000); return;
        }
      }
    });
  }, { passive: true, capture: true });
  box.addEventListener("mouseenter", () => clearTimeout(hideTimer));
  box.addEventListener("mouseleave", () => hideSoon(1500));
  document.addEventListener("fullscreenchange", () => { attach(); if (video) requestAnimationFrame(place); });
  addEventListener("scroll", () => video && requestAnimationFrame(place), { passive: true, capture: true });

  x.onclick = (e) => { e.stopPropagation(); menuOpen ? closeMenu() : openOffMenu(); };
  function offItem(label, sub, fn) {
    const b = el("button", "item"); b.append(el("span", "", label), el("small", "", sub));
    b.onclick = (e) => { e.stopPropagation(); fn(); };
    return b;
  }
  function openOffMenu() {
    menuOpen = true; menu.classList.add("open"); clearTimeout(hideTimer);
    const site = VG.siteKey(location.href);
    setMenu(el("h4", "", "Hide this button"),
      offItem("Hide for this video", "", () => { if (video) dismissed.add(video); hide(true); }),
      offItem("Don't show on " + site, "this site", async () => {
        const s = await VG.getSettings();
        await VG.saveSettings({ buttons_off_sites: [...new Set([...(s.buttons_off_sites || []), site])] });
        hide(true);
      }),
      offItem("Turn off everywhere", "all sites", async () => { await VG.saveSettings({ video_panel: false }); hide(true); }),
      el("div", "sep"),
      el("div", "msg", "Turn it back on any time: click the UDM icon → “Buttons on videos”."));
  }
  dl.onclick = (e) => { e.stopPropagation(); menuOpen ? closeMenu() : openMenu(); };
  document.addEventListener("mousedown", e => { if (menuOpen && !e.composedPath().includes(host)) closeMenu(); }, true);

  // ---------- the video's name ----------
  function videoName() {
    const meta = n => ((document.querySelector(`meta[property="${n}"],meta[name="${n}"]`) || {}).content || "").trim();
    const fromVideo = video ? (video.getAttribute("title") || video.getAttribute("aria-label") || video.dataset.title || "") : "";
    const h1 = ((document.querySelector("h1") || {}).innerText || "").trim();
    const t = (document.title || "").replace(/\s+[-|–—:]\s+[^-|–—:]{2,40}$/, "").trim();
    return (fromVideo || meta("og:title") || meta("twitter:title") || (h1.length < 200 ? h1 : "") || t).slice(0, 150);
  }

  // ---------- the quality list ----------
  function closeMenu() { menuOpen = false; menu.classList.remove("open"); }
  function setMenu(...nodes) { menu.textContent = ""; menu.append(...nodes); }
  async function openMenu() {
    menuOpen = true;
    menu.classList.add("open");
    clearTimeout(hideTimer);
    const name = videoName();
    const head = [el("h4", "", "Download this video"), el("div", "name", name || location.hostname)];
    const key = (video && video.currentSrc) + "|" + location.href;
    if (!options || optionsFor !== key) {
      const wait = el("div", "msg"); wait.append(el("span", "spin"), "Finding the qualities…");
      setMenu(...head, wait);
      try {
        options = await VG.send({ type: "videoOptions", page: location.href, src: video ? video.currentSrc : "", name });
        optionsFor = key;
      } catch (e) { options = { options: [], error: e.message }; }
    }
    if (!menuOpen) return;
    const r = options || {};
    if (r.offline) {
      setMenu(...head, el("div", "msg err", "The UDM app isn't running. Open UDM on your computer, then click Download again."));
      options = null;
      return;
    }
    const opts = r.options || [];
    if (!opts.length) {
      const tip = el("div", "msg", "UDM hasn't found this video's stream yet. Play the video for a few seconds, then click " +
        "Download again. (Protected videos like Netflix or Prime Video can't be downloaded.)");
      setMenu(...head, tip);
      options = null;
      return;
    }
    const nodes = [...head];
    opts.forEach((o, i) => {
      const it = el("button", "item" + (i === 0 ? " best" : ""));
      it.append(el("span", "", o.label + (o.live ? " · Live" : "")), el("small", "", o.sub || ""));
      it.onclick = () => go({ option: o, name: r.name || name });
      nodes.push(it);
    });
    nodes.push(el("div", "sep"));
    const au = el("button", "item"); au.append(el("span", "", "🎵 Audio only"), el("small", "", "MP3"));
    au.onclick = () => go({ option: opts[0], name: r.name || name, audio: true });
    const more = el("button", "item"); more.append(el("span", "", "✂️ Trim / more options…"), el("small", "", "UDM"));
    more.onclick = () => { closeMenu(); VG.send({ type: "openApp", url: opts[0].url, referer: location.href, name: r.name || name }).catch(() => {}); };
    nodes.push(au, more);
    setMenu(...nodes);
  }
  async function go(req) {
    setMenu(el("h4", "", "Download this video"), el("div", "name", req.name || ""), (() => { const m = el("div", "msg"); m.append(el("span", "spin"), "Sending to UDM…"); return m; })());
    try {
      await VG.send(Object.assign({ type: "videoDownload", page: location.href }, req));
      setMenu(el("h4", "", "Download this video"), el("div", "name", req.name || ""),
              el("div", "msg ok", "✓ Downloading in UDM" + (req.audio ? " (audio)" : " – " + req.option.label)));
      setTimeout(() => { closeMenu(); hideSoon(800); }, 2200);
    } catch (e) {
      setMenu(el("h4", "", "Download this video"), el("div", "msg err", e.message || String(e)));
    }
  }
})();
