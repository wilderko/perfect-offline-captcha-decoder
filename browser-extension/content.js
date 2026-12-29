(() => {
  "use strict";

  if (globalThis.__cdcCaptchaDecoderLoaded) return;
  globalThis.__cdcCaptchaDecoderLoaded = true;

  const HAS_BROWSER = typeof browser !== "undefined" && !!browser.runtime;
  const API = HAS_BROWSER ? browser : chrome;
  const IS_TOP = window === window.top;
  const CAPTCHA_IMG_RE = /(captcha|verifycode|verify[_-]?code|vcode|securimage|kcaptcha|recaptcha|hcaptcha|turnstile|security[_-]?code|auth[_-]?code|checkcode|验证码|kód)/i;
  const CAPTCHA_FRAME_RE = /(recaptcha|hcaptcha|turnstile|arkoselabs|funcaptcha|geetest|captcha)/i;
  const SUBMIT_RE = /(verify|submit|check|continue|next|skip|solve|confirm|proceed|overiť|ověřit|potvrdiť|pokračovať|ďalej|odeslať|prihlásiť)/i;

  let cfg = { autoSolve: true, humanize: true, autoSubmit: true };
  let solving = false;
  let overlayHost = null;
  let overlayText = null;
  const seen = new Map();
  let scanTimer = null;
  let cursor = null;
  let mouseDown = false;
  const pendingFrameDone = new Map();

  function sendMessage(msg) {
    if (HAS_BROWSER && browser.runtime && browser.runtime.sendMessage) {
      return browser.runtime.sendMessage(msg);
    }
    return new Promise((resolve) => {
      chrome.runtime.sendMessage(msg, (res) => {
        if (chrome.runtime.lastError) resolve({ ok: false, error: chrome.runtime.lastError.message });
        else resolve(res || { ok: false, error: "No response" });
      });
    });
  }

  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, Math.max(0, ms)));
  }

  function uniform(lo, hi) {
    return lo + Math.random() * (hi - lo);
  }

  function gauss(sigma) {
    let u = 0;
    while (u === 0) u = Math.random();
    return sigma * Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * Math.random());
  }

  function clampX(x) {
    return Math.max(1, Math.min(window.innerWidth - 1, x));
  }

  function clampY(y) {
    return Math.max(1, Math.min(window.innerHeight - 1, y));
  }

  function ensureOverlay() {
    if (!IS_TOP) return;
    if (overlayHost && document.documentElement.contains(overlayHost)) return;
    overlayHost = document.createElement("div");
    overlayHost.id = "cdc-captcha-decoder-overlay";
    overlayHost.style.cssText = "position:fixed;left:0;top:0;width:0;height:0;z-index:2147483647;pointer-events:none;";
    const root = overlayHost.attachShadow ? overlayHost.attachShadow({ mode: "open" }) : overlayHost;
    const box = document.createElement("div");
    box.style.cssText = [
      "position:fixed", "right:16px", "bottom:16px", "max-width:360px",
      "padding:10px 14px", "border-radius:12px", "background:#0b0f14", "color:#e6edf3",
      "border:1.5px solid #22c55e", "box-shadow:0 10px 30px rgba(0,0,0,.45)",
      "font:600 13px/1.35 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif",
      "display:none", "pointer-events:auto", "white-space:pre-wrap",
    ].join(";");
    root.appendChild(box);
    overlayText = box;
    (document.documentElement || document.body).appendChild(overlayHost);
  }

  function showStatus(text, isError) {
    if (IS_TOP) {
      ensureOverlay();
      if (!overlayText) return;
      if (!text) { overlayText.style.display = "none"; return; }
      overlayText.style.display = "block";
      overlayText.style.borderColor = isError ? "#ef4444" : "#22c55e";
      overlayText.textContent = text;
      clearTimeout(showStatus._timer);
      if (!isError) showStatus._timer = setTimeout(() => { if (overlayText) overlayText.style.display = "none"; }, 5500);
    } else if (window.parent && window.parent !== window) {
      try { window.parent.postMessage({ source: "cdc-frame", type: "CDC_STATUS", text, isError: !!isError }, "*"); } catch (_) {}
    }
  }

  function isVisible(el) {
    if (!el || !el.isConnected) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 20 || r.height < 14) return false;
    const st = window.getComputedStyle(el);
    if (!st || st.display === "none" || st.visibility === "hidden" || parseFloat(st.opacity || "1") === 0) return false;
    return true;
  }

  function insideOverlay(el) {
    return !!(overlayHost && (el === overlayHost || overlayHost.contains(el)));
  }

  function isCaptchaImage(img) {
    if (!img || insideOverlay(img)) return false;
    const r = img.getBoundingClientRect();
    if (r.width < 30 || r.height < 16) return false;
    const nw = img.naturalWidth || r.width;
    const nh = img.naturalHeight || r.height;
    if (nw < 30 || nh < 15) return false;
    const hay = [img.src, img.currentSrc, img.id, img.name, img.className, img.alt, img.title, img.getAttribute("aria-label")]
      .filter((v) => typeof v === "string").join(" ");
    return CAPTCHA_IMG_RE.test(hay);
  }

  function isCaptchaFrame(frame) {
    if (!frame || insideOverlay(frame)) return false;
    const r = frame.getBoundingClientRect();
    if (r.width < 60 || r.height < 40) return false;
    const hay = [frame.src, frame.id, frame.name, frame.title, frame.getAttribute("aria-label"), frame.getAttribute("data-sitekey")]
      .filter((v) => typeof v === "string").join(" ");
    if (!CAPTCHA_FRAME_RE.test(hay)) return false;
    return isVisible(frame);
  }

  function candidates() {
    const out = [];
    const grids = findGridElements();
    for (const g of grids) out.push({ el: g, kind: "grid" });
    const frames = Array.from(document.querySelectorAll("iframe")).filter(isCaptchaFrame);
    for (const f of frames) out.push({ el: f, kind: "frame" });
    const inGrid = (el) => grids.some((g) => g === el || g.contains(el));
    const imgs = Array.from(document.querySelectorAll("img, canvas")).filter((el) => {
      if (inGrid(el)) return false;
      if (el.tagName === "IMG") return isCaptchaImage(el);
      if (!isVisible(el) || insideOverlay(el)) return false;
      const hay = [el.id, el.className, el.getAttribute("aria-label"), el.closest("form")?.id, el.closest("form")?.className]
        .filter((v) => typeof v === "string").join(" ");
      return /captcha|verify|vcode/i.test(hay) && el.getBoundingClientRect().width >= 80 && el.getBoundingClientRect().height >= 25;
    });
    for (const el of imgs) out.push({ el, kind: "image" });
    const r = (x) => x.getBoundingClientRect();
    const rank = (c) => c.kind === "grid" ? 0 : (c.kind === "frame" ? 1 : 2);
    out.sort((a, b) => rank(a) - rank(b) || (r(b.el).width * r(b.el).height) - (r(a.el).width * r(a.el).height));
    return out;
  }

  function fingerprint(el, kind) {
    const r = el.getBoundingClientRect();
    const src = el.tagName === "IFRAME" ? el.src : (el.src || el.currentSrc || el.id || "");
    return [kind, Math.round(r.left), Math.round(r.top), Math.round(r.width), Math.round(r.height), String(src).slice(0, 160)].join("|");
  }

  function wasSeen(fp) {
    const t = seen.get(fp);
    if (t && Date.now() - t < 15000) return true;
    seen.set(fp, Date.now());
    if (seen.size > 80) {
      for (const [k, v] of seen) if (Date.now() - v > 30000) seen.delete(k);
    }
    return false;
  }

  function loadImage(dataUrl) {
    return new Promise((resolve, reject) => {
      const img = new Image();
      img.onload = () => resolve(img);
      img.onerror = () => reject(new Error("Screenshot decode failed"));
      img.src = dataUrl;
    });
  }

  async function cropRectBase64(rect) {
    const dpr = window.devicePixelRatio || 1;
    const left = Math.max(0, rect.left);
    const top = Math.max(0, rect.top);
    const right = Math.min(window.innerWidth, rect.right);
    const bottom = Math.min(window.innerHeight, rect.bottom);
    const w = Math.max(1, Math.round((right - left) * dpr));
    const h = Math.max(1, Math.round((bottom - top) * dpr));
    if (right - left < 10 || bottom - top < 10) throw new Error("CAPTCHA is outside the visible viewport");
    const cap = await sendMessage({ type: "CDC_CAPTURE_VISIBLE" });
    if (!cap || !cap.ok) throw new Error((cap && cap.error) || "Cannot capture tab");
    const img = await loadImage(cap.dataUrl);
    const canvas = document.createElement("canvas");
    canvas.width = w;
    canvas.height = h;
    const ctx = canvas.getContext("2d");
    ctx.drawImage(img, Math.round(left * dpr), Math.round(top * dpr), w, h, 0, 0, w, h);
    return canvas.toDataURL("image/png").split(",", 2)[1];
  }

  async function captureElement(el) {
    if (!isVisible(el)) throw new Error("CAPTCHA element is not visible");
    if (el.tagName === "IMG") {
      for (let k = 0; k < 20; k++) {
        if (el.complete && el.naturalWidth > 0) break;
        await sleep(120);
      }
    }
    const r0 = el.getBoundingClientRect();
    const fullyVisible = r0.top >= 0 && r0.left >= 0 && r0.bottom <= window.innerHeight && r0.right <= window.innerWidth;
    if (!fullyVisible) {
      try { el.scrollIntoView({ block: "center", inline: "center", behavior: "instant" }); } catch (_) {}
      await sleep(220);
    }
    return cropRectBase64(el.getBoundingClientRect());
  }

  function hashString(s) {
    let h = 5381;
    for (let i = 0; i < s.length; i += 7) h = ((h << 5) + h + s.charCodeAt(i)) | 0;
    return h;
  }

  // ── Humanized pointer (CaptchaKraken myuri trajectories from the local app, JS fallback) ──

  function seedCursor() {
    if (cursor) return;
    const ax = window.innerWidth * uniform(0.35, 0.65);
    const ay = window.innerHeight * uniform(0.35, 0.65);
    cursor = { x: clampX(ax), y: clampY(ay) };
    dispatchMouse("mousemove", cursor.x, cursor.y);
  }

  function dispatchMouse(type, x, y) {
    const target = document.elementFromPoint(x, y) || document.documentElement || document.body;
    if (!target) return;
    const buttons = type === "mousedown" ? 1 : (mouseDown ? 1 : 0);
    const common = {
      bubbles: true, cancelable: true, composed: true, view: window,
      clientX: x, clientY: y, screenX: x, screenY: y, button: 0, buttons,
    };
    try {
      if (type === "mousemove") {
        if (typeof PointerEvent === "function") {
          target.dispatchEvent(new PointerEvent("pointermove", { ...common, pointerId: 1, pointerType: "mouse", isPrimary: true }));
        }
        target.dispatchEvent(new MouseEvent("mousemove", common));
      } else if (type === "mousedown") {
        mouseDown = true;
        if (typeof PointerEvent === "function") {
          target.dispatchEvent(new PointerEvent("pointerdown", { ...common, buttons: 1, pointerId: 1, pointerType: "mouse", isPrimary: true }));
        }
        target.dispatchEvent(new MouseEvent("mousedown", { ...common, buttons: 1 }));
      } else if (type === "mouseup") {
        mouseDown = false;
        if (typeof PointerEvent === "function") {
          target.dispatchEvent(new PointerEvent("pointerup", { ...common, buttons: 0, pointerId: 1, pointerType: "mouse", isPrimary: true }));
        }
        target.dispatchEvent(new MouseEvent("mouseup", { ...common, buttons: 0 }));
      } else if (type === "click") {
        target.dispatchEvent(new MouseEvent("click", { ...common, buttons: 0 }));
      }
    } catch (_) {}
  }

  function fallbackTrajectory(from, to) {
    const dx = to.x - from.x;
    const dy = to.y - from.y;
    const dist = Math.hypot(dx, dy);
    if (dist < 1) return [[to.x, to.y, 0]];
    const duration = Math.min(1200, Math.max(140, 90 + 110 * Math.log2(dist / 8 + 1))) * uniform(0.85, 1.2);
    const spread = Math.max(3, Math.min(0.15 * dist, 70));
    const perp = Math.atan2(dy, dx) + Math.PI / 2;
    const bend = (Math.random() < 0.5 ? -1 : 1) * uniform(0.15, 1) * spread;
    const cx = (from.x + to.x) / 2 + Math.cos(perp) * bend;
    const cy = (from.y + to.y) / 2 + Math.sin(perp) * bend;
    const steps = Math.max(8, Math.ceil(duration / 12));
    const out = [];
    for (let i = 0; i <= steps; i++) {
      const u = i / steps;
      const e = u * u * (3 - 2 * u);
      const inv = 1 - e;
      const x = inv * inv * from.x + 2 * inv * e * cx + e * e * to.x + gauss(0.45);
      const y = inv * inv * from.y + 2 * inv * e * cy + e * e * to.y + gauss(0.45);
      out.push([x, y, u * duration]);
    }
    out[out.length - 1] = [to.x, to.y, duration];
    return out;
  }

  function validTrajectory(points) {
    if (!Array.isArray(points) || points.length < 2 || points.length > 5000) return false;
    for (const p of points) {
      if (!Array.isArray(p) || p.length < 3) return false;
      if (![p[0], p[1], p[2]].every((n) => typeof n === "number" && Number.isFinite(n))) return false;
    }
    return true;
  }

  async function humanMoveTo(x, y) {
    seedCursor();
    const tx = clampX(x);
    const ty = clampY(y);
    if (Math.hypot(tx - cursor.x, ty - cursor.y) < 0.6) return;
    let traj = null;
    if (cfg.humanize !== false) {
      const res = await sendMessage({ type: "CDC_HUMANIZE", from: [cursor.x, cursor.y], to: [tx, ty] });
      if (res && res.ok && validTrajectory(res.points)) traj = res.points;
    }
    if (!traj) traj = fallbackTrajectory(cursor, { x: tx, y: ty });
    let prevT = 0;
    for (let i = 0; i < traj.length; i++) {
      const p = traj[i];
      const px = clampX(Number(p[0]));
      const py = clampY(Number(p[1]));
      const t = Number(p[2]);
      if (i === 0 && Math.hypot(px - cursor.x, py - cursor.y) < 0.5) { prevT = Math.max(prevT, t); continue; }
      const wait = t - prevT;
      if (wait > 0) await sleep(Math.min(wait, 240));
      prevT = Math.max(prevT, t);
      cursor.x = px;
      cursor.y = py;
      dispatchMouse("mousemove", px, py);
    }
    cursor.x = tx;
    cursor.y = ty;
    dispatchMouse("mousemove", tx, ty);
  }

  async function humanClick(x, y) {
    const tx = clampX(x);
    const ty = clampY(y);
    await humanMoveTo(tx, ty);
    await sleep(uniform(35, 90));
    const jx = clampX(tx + gauss(0.8));
    const jy = clampY(ty + gauss(0.8));
    cursor.x = jx; cursor.y = jy;
    dispatchMouse("mousemove", jx, jy);
    await sleep(uniform(18, 48));
    cursor.x = tx; cursor.y = ty;
    dispatchMouse("mousemove", tx, ty);
    await sleep(uniform(12, 30));
    dispatchMouse("mousedown", tx, ty);
    await sleep(uniform(25, 70));
    dispatchMouse("mouseup", tx, ty);
    dispatchMouse("click", tx, ty);
    await sleep(uniform(80, 190));
  }

  async function humanDrag(x1, y1, x2, y2) {
    const sx = clampX(x1), sy = clampY(y1), ex = clampX(x2), ey = clampY(y2);
    await humanMoveTo(sx, sy);
    await sleep(uniform(40, 90));
    dispatchMouse("mousedown", sx, sy);
    await sleep(uniform(55, 110));
    await humanMoveTo(ex, ey);
    await sleep(uniform(35, 75));
    dispatchMouse("mouseup", ex, ey);
    await sleep(uniform(120, 240));
  }

  async function humanHold(x, y, ms) {
    const tx = clampX(x), ty = clampY(y);
    await humanMoveTo(tx, ty);
    await sleep(uniform(40, 80));
    dispatchMouse("mousedown", tx, ty);
    const t0 = Date.now();
    try {
      while (Date.now() - t0 < ms) {
        await sleep(uniform(180, 320));
        const jx = clampX(tx + gauss(0.9));
        const jy = clampY(ty + gauss(0.9));
        cursor.x = jx; cursor.y = jy;
        dispatchMouse("mousemove", jx, jy);
      }
    } finally {
      dispatchMouse("mouseup", tx, ty);
    }
    await sleep(uniform(140, 260));
  }

  function isUsableInput(el) {
    if (!el || !el.isConnected) return false;
    if (el.tagName !== "INPUT" && el.tagName !== "TEXTAREA") return false;
    if (el.disabled || el.readOnly) return false;
    if (el.tagName === "INPUT" && el.type && !["text", "search", "tel", "email", ""].includes(String(el.type).toLowerCase())) return false;
    const r = el.getBoundingClientRect();
    return r.width > 20 && r.height > 10;
  }

  function findInputNear(el) {
    const form = el.closest && el.closest("form");
    if (form) {
      const inputs = Array.from(form.querySelectorAll("input, textarea")).filter(isUsableInput);
      if (inputs.length) {
        return inputs.find((i) => /captcha|verify|code|vcode/i.test(`${i.name} ${i.id} ${i.placeholder}`)) || inputs[0];
      }
    }
    let node = el;
    for (let depth = 0; depth < 5 && node; depth++) {
      const parent = node.parentElement;
      if (!parent) break;
      const inputs = Array.from(parent.querySelectorAll("input, textarea")).filter(isUsableInput);
      if (inputs.length) return inputs[0];
      node = parent;
    }
    const all = Array.from(document.querySelectorAll("input, textarea")).filter(isUsableInput);
    let best = null, bestD = Infinity;
    const r = el.getBoundingClientRect();
    const cx = r.left + r.width / 2, cy = r.top + r.height / 2;
    for (const i of all) {
      const ir = i.getBoundingClientRect();
      const d = Math.hypot(ir.left + ir.width / 2 - cx, ir.top + ir.height / 2 - cy);
      if (d < bestD) { bestD = d; best = i; }
    }
    return bestD < 900 ? best : null;
  }

  function setNativeValue(el, value) {
    try {
      const proto = el.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const desc = Object.getOwnPropertyDescriptor(proto, "value");
      if (desc && typeof desc.set === "function") desc.set.call(el, value);
      else el.value = value;
    } catch (_) {
      try { el.value = value; } catch (_) {}
    }
    try {
      el.dispatchEvent(new Event("input", { bubbles: true }));
      el.dispatchEvent(new Event("change", { bubbles: true }));
    } catch (_) {}
  }

  async function typeTextHuman(text) {
    if (!text) return false;
    let target = document.activeElement;
    if (!isUsableInput(target) && !(target && target.isContentEditable)) {
      target = Array.from(document.querySelectorAll("input, textarea, [contenteditable='true']")).find((el) => isVisible(el) && (isUsableInput(el) || el.isContentEditable));
    }
    if (!target) return false;
    const r = target.getBoundingClientRect();
    if (r.width > 10 && r.height > 10) {
      await humanClick(r.left + r.width * uniform(0.3, 0.7), r.top + r.height * uniform(0.35, 0.65));
    }
    try { target.focus(); } catch (_) {}
    if (target.isContentEditable) {
      target.textContent = "";
      for (const ch of String(text)) {
        target.textContent += ch;
        target.dispatchEvent(new InputEvent("input", { bubbles: true, data: ch, inputType: "insertText" }));
        await sleep(uniform(45, 135));
      }
      return true;
    }
    try {
      target.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, key: "a", ctrlKey: true }));
      setNativeValue(target, "");
      target.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "a", ctrlKey: true }));
    } catch (_) {}
    let value = "";
    for (const ch of String(text)) {
      target.dispatchEvent(new KeyboardEvent("keydown", { bubbles: true, key: ch }));
      value += ch;
      setNativeValue(target, value);
      target.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: ch }));
      await sleep(uniform(45, 135));
    }
    try {
      target.style.outline = "2px solid #22c55e";
      setTimeout(() => { inputOutlineClear(target); }, 2200);
    } catch (_) {}
    return true;
  }

  function inputOutlineClear(el) {
    try { el.style.outline = ""; } catch (_) {}
  }

  function toPx(point, bounds) {
    if (!Array.isArray(point) || point.length < 2) return null;
    const x = Number(point[0]), y = Number(point[1]);
    if (!Number.isFinite(x) || !Number.isFinite(y)) return null;
    const b = bounds || { left: 0, top: 0, width: window.innerWidth, height: window.innerHeight };
    return [b.left + x / 1000 * b.width, b.top + y / 1000 * b.height];
  }

  function findSliderHandle() {
    const selectors = [
      ".geetest_slider_button", ".nc_iconfont.btn_slide", "[class*='slider'] [class*='handle']",
      "[class*='slider'] [class*='button']", "[class*='slide'] [class*='btn']", "[role='slider']",
    ];
    for (const sel of selectors) {
      for (const el of document.querySelectorAll(sel)) {
        if (!isVisible(el)) continue;
        const r = el.getBoundingClientRect();
        if (r.width < 8 || r.height < 8 || r.width > 160 || r.height > 160) continue;
        return [r.left + r.width / 2, r.top + r.height / 2];
      }
    }
    return null;
  }

  async function applyAction(action, bounds) {
    if (!action || typeof action !== "object") return;
    const kind = String(action.action || "").toLowerCase();
    if (kind === "type") {
      await typeTextHuman(String(action.text || ""));
      return;
    }
    if (kind === "click" && Array.isArray(action.points)) {
      const pts = [];
      for (const p of action.points) {
        if (!Array.isArray(p) || p.length < 2) continue;
        const x = Number(p[0]), y = Number(p[1]);
        if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
        if (pts.some((q) => Math.abs(q[0] - x) <= 25 && Math.abs(q[1] - y) <= 25)) continue;
        pts.push([x, y]);
      }
      for (const p of pts) {
        const xy = toPx(p, bounds);
        if (!xy) continue;
        await humanClick(xy[0], xy[1]);
        await sleep(uniform(140, 300));
      }
      return;
    }
    if (kind === "refresh") {
      if (Array.isArray(action.points) && action.points.length) {
        const xy = toPx(action.points[0], bounds);
        if (xy) await humanClick(xy[0], xy[1]);
      }
      return;
    }
    if (kind === "drag" && Array.isArray(action.drags)) {
      for (const d of action.drags) {
        if (!d) continue;
        let a = toPx(d.from, bounds);
        const b = toPx(d.to, bounds);
        if (!a) a = findSliderHandle();
        if (a && b) {
          await humanDrag(a[0], a[1], b[0], b[1]);
          await sleep(uniform(180, 360));
        } else if (b) {
          await humanClick(b[0], b[1]);
        }
      }
      return;
    }
    if (kind === "slide") {
      let a = toPx(action.handle, bounds) || toPx(action.from, bounds);
      const b = toPx(action.to, bounds);
      if (!a) a = findSliderHandle();
      if (a && b) await humanDrag(a[0], a[1], b[0], b[1]);
      return;
    }
    if (kind === "hold") {
      const a = toPx(action.press, bounds) || toPx(action.from, bounds);
      if (a) await humanHold(a[0], a[1], 1300);
    }
  }

  async function applyActions(actions, bounds) {
    const list = Array.isArray(actions) ? actions : (actions ? [actions] : []);
    for (const action of list) {
      await applyAction(action, bounds);
      await sleep(uniform(140, 260));
    }
  }

  function visibleSubmitButton(root) {
    const scope = root || document;
    const els = Array.from(scope.querySelectorAll(
      "button, input[type=submit], input[type=button], [role=button], a, [class*='btn' i], [class*='button' i], [id*='verify' i], [id*='submit' i], [id*='next' i]"
    ));
    for (const el of els) {
      if (!isVisible(el) || insideOverlay(el) || el.disabled) continue;
      const r = el.getBoundingClientRect();
      if (r.width < 12 || r.height < 8 || r.width > 460 || r.height > 160) continue;
      const label = [el.textContent, el.value, el.getAttribute("aria-label"), el.title].filter((v) => typeof v === "string").join(" ").replace(/\s+/g, " ").trim();
      if (!label || label.length > 90) continue;
      if (!SUBMIT_RE.test(label)) continue;
      try {
        const st = window.getComputedStyle(el);
        const clickable = ["BUTTON", "A", "INPUT"].includes(el.tagName) || el.getAttribute("role") === "button" ||
          (st && st.cursor === "pointer") || /btn|button|verify|submit|next/i.test(String(el.className) + " " + String(el.id));
        if (!clickable) continue;
      } catch (_) {}
      return el;
    }
    return null;
  }

  async function clickSubmitButton(root) {
    if (cfg.autoSubmit === false) return false;
    const btn = visibleSubmitButton(root);
    if (!btn) return false;
    const r = btn.getBoundingClientRect();
    await humanClick(r.left + r.width * uniform(0.35, 0.65), r.top + r.height * uniform(0.35, 0.65));
    await sleep(uniform(300, 500));
    return true;
  }

  function waitForFrameDone(requestId, timeoutMs) {
    return new Promise((resolve) => {
      let done = false;
      const finish = (payload) => {
        if (done) return;
        done = true;
        clearTimeout(timer);
        pendingFrameDone.delete(requestId);
        resolve(payload || {});
      };
      const timer = setTimeout(() => {
        if (done) return;
        done = true;
        pendingFrameDone.delete(requestId);
        resolve(null);
      }, timeoutMs);
      pendingFrameDone.set(requestId, finish);
    });
  }

  function isCheckboxFrame(frame) {
    try {
      const r = frame.getBoundingClientRect();
      const src = String(frame.src || "");
      if (/recaptcha\/api2\/anchor|recaptcha.*anchor|hcaptcha.*(checkbox|anchor)|challenges\.cloudflare\.com/i.test(src) && r.height <= 160) return true;
      if (r.height <= 110 && r.width >= 140 && r.width <= 420 && /captcha|turnstile/i.test(src + " " + (frame.title || ""))) return true;
    } catch (_) {}
    return false;
  }

  function summarizeResult(result) {
    const answer = (result && result.answer) || {};
    if (answer.action === "type" && answer.text) return `Solved: ${answer.text}`;
    if (answer.action) return `Solved: ${answer.action} (${result.engine || result.model || "local"})`;
    return "Solved";
  }

  function findGridElements() {
    const out = [];
    const els = Array.from(document.querySelectorAll("div, section, form, main"));
    for (const el of els) {
      if (insideOverlay(el) || !isVisible(el)) continue;
      const imgs = el.querySelectorAll("img");
      if (imgs.length < 4) continue;
      const hay = String(el.className || "") + " " + String(el.id || "");
      if (!/captcha/i.test(hay)) continue;
      const r = el.getBoundingClientRect();
      if (r.width < 160 || r.height < 160 || r.width > 1400 || r.height > 1400) continue;
      const txt = String(el.textContent || "").replace(/\s+/g, " ").trim();
      if (!/select|choose|click|find|pick|verify|grid/i.test(txt)) continue;
      // Skip inner grid-only wrappers that have no instruction text.
      out.push(el);
    }
    // Prefer the narrowest container that still carries the instruction text.
    out.sort((a, b) => {
      const ra = a.getBoundingClientRect(), rb = b.getBoundingClientRect();
      return ra.width * ra.height - rb.width * rb.height;
    });
    return out;
  }

  function gridBounds(container) {
    const cr = container.getBoundingClientRect();
    let bottom = cr.bottom, right = cr.right;
    const grid = container.querySelector(".captchaGrid, [class*='captcha-grid' i], [class*='captchaGrid' i], [class*='grid' i]");
    if (grid && isVisible(grid)) {
      const gr = grid.getBoundingClientRect();
      bottom = Math.min(cr.bottom, gr.bottom);
      right = Math.min(cr.right, Math.max(gr.right, cr.left + 100));
    }
    return { left: cr.left, top: cr.top, width: Math.max(1, right - cr.left), height: Math.max(1, bottom - cr.top) };
  }

  async function captureGridRect(container) {
    const imgs = Array.from(container.querySelectorAll("img"));
    for (let k = 0; k < 25; k++) {
      if (imgs.length > 0 && imgs.every((i) => i.complete && i.naturalWidth > 0)) break;
      await sleep(120);
    }
    let r = container.getBoundingClientRect();
    const fully = r.top >= 0 && r.left >= 0 && r.bottom <= window.innerHeight && r.right <= window.innerWidth;
    if (!fully) {
      try { container.scrollIntoView({ block: "center", inline: "center", behavior: "instant" }); } catch (_) {}
      await sleep(220);
    }
    const bounds = gridBounds(container);
    const clipped = {
      left: Math.max(0, bounds.left), top: Math.max(0, bounds.top),
      right: Math.min(window.innerWidth, bounds.left + bounds.width),
      bottom: Math.min(window.innerHeight, bounds.top + bounds.height),
    };
    if (clipped.right - clipped.left < 20 || clipped.bottom - clipped.top < 20) throw new Error("CAPTCHA grid is outside the visible viewport");
    const image = await cropRectBase64(clipped);
    const visibleBounds = { left: clipped.left, top: clipped.top, width: clipped.right - clipped.left, height: clipped.bottom - clipped.top };
    return { image, bounds: visibleBounds };
  }

  async function solveGridElement(container, force) {
    if (solving) return false;
    const fp = "grid|" + fingerprint(container, "grid");
    if (!force && wasSeen(fp)) return false;
    if (!force) seen.set(fp, Date.now());
    solving = true;
    showStatus("Captcha Decoder: solving CAPTCHA grid…", false);
    try {
      let avoid = [];
      let lastHash = null;
      let lastPoints = [];
      let lastAnswerKey = "";
      for (let round = 0; round < 5; round++) {
        if (!document.documentElement.contains(container) || !isVisible(container) || container.querySelectorAll("img").length < 4) {
          showStatus("Solved — CAPTCHA completed", false);
          return true;
        }
        const { image, bounds } = await captureGridRect(container);
        const h = hashString(image);
        if (lastHash !== null && h !== lastHash) { avoid = []; lastPoints = []; lastAnswerKey = ""; }
        lastHash = h;
        if (lastPoints.length) {
          for (const p of lastPoints) {
            const xy = toPx(p, bounds);
            if (xy) await humanClick(xy[0], xy[1]);
            await sleep(uniform(120, 240));
          }
          lastPoints = [];
          await sleep(uniform(200, 350));
        }
        const res = await sendMessage({ type: "CDC_SOLVE", image, textMode: false, avoid });
        if (!res || !res.ok) {
          if (res && res.modelNotReady) showStatus("Captcha Decoder: model is not downloaded yet. Open the Captcha Decoder app to finish the automatic model download.", true);
          else showStatus(`Captcha Decoder: ${(res && res.error) || "Solve failed"}`, true);
          return false;
        }
        const result = res.result || {};
        const actions = result.actions || (result.answer ? [result.answer] : []);
        if (result.answer) avoid.push(result.answer);
        const ansAct = (result.answer && result.answer.action) || "";
        const key = JSON.stringify(actions);
        if (key === lastAnswerKey) {
          showStatus("Captcha Decoder: model could not find another answer for this grid", true);
          return false;
        }
        lastAnswerKey = key;
        const answerPts = [];
        for (const a of actions) {
          if (a && a.action === "click" && Array.isArray(a.points)) {
            for (const p of a.points) {
              if (!Array.isArray(p) || p.length < 2) continue;
              const x = Number(p[0]), y = Number(p[1]);
              if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
              if (answerPts.some((q) => Math.abs(q[0] - x) <= 25 && Math.abs(q[1] - y) <= 25)) continue;
              answerPts.push([x, y]);
            }
          }
        }
        if (ansAct === "click" || ansAct === "drag" || ansAct === "slide" || ansAct === "hold") {
          await applyActions(actions, bounds);
          lastPoints = answerPts;
        } else {
          showStatus("Captcha Decoder: unsupported grid answer", true);
          return false;
        }
        await sleep(uniform(250, 450));
        const btn = visibleSubmitButton(container) || visibleSubmitButton(document);
        if (btn) {
          const br = btn.getBoundingClientRect();
          await humanClick(br.left + br.width * uniform(0.35, 0.65), br.top + br.height * uniform(0.35, 0.65));
        }
        await sleep(uniform(1100, 1500));
        if (!document.documentElement.contains(container) || !isVisible(container) || container.querySelectorAll("img").length < 4) {
          showStatus("Solved — CAPTCHA completed", false);
          return true;
        }
        const pageTxt = String(document.body && document.body.innerText || "").slice(0, 3000);
        if (/you (are|win|did it|passed|made it)|human verified|success|congratulations|level (up|complete)/i.test(pageTxt)) {
          showStatus("Solved — CAPTCHA game completed", false);
          return true;
        }
        // Same grid after Verify: retry with the next alternative answer.
        showStatus(`Captcha Decoder: clicked CAPTCHA grid (round ${round + 1})`, false);
      }
      showStatus("Captcha Decoder: solved CAPTCHA grid", false);
      return true;
    } catch (err) {
      showStatus(`Captcha Decoder: ${(err && err.message) || "failed"}`, true);
      return false;
    } finally {
      solving = false;
    }
  }

  function dedupePoints(points) {
    const pts = [];
    for (const p of (Array.isArray(points) ? points : [])) {
      if (!Array.isArray(p) || p.length < 2) continue;
      const x = Number(p[0]), y = Number(p[1]);
      if (!Number.isFinite(x) || !Number.isFinite(y)) continue;
      if (pts.some((q) => Math.abs(q[0] - x) <= 25 && Math.abs(q[1] - y) <= 25)) continue;
      pts.push([x, y]);
    }
    return pts;
  }

  function isRecaptchaBframe(frame) {
    try { return /recaptcha\/(api2|enterprise)\/bframe/i.test(String(frame.src || "")); } catch (_) { return false; }
  }

  async function frameCommand(frame, payload, timeoutMs) {
    const reqId = "cdc-" + Date.now() + "-" + Math.floor(Math.random() * 1e9);
    const done = waitForFrameDone(reqId, timeoutMs || 15000);
    try {
      frame.contentWindow.postMessage({ source: "cdc-top", ...payload, requestId: reqId }, "*");
    } catch (_) {}
    return await done;
  }

  async function waitFrameTiles(frame) {
    const p = await frameCommand(frame, { type: "CDC_WAIT_TILES" }, 11000);
    return !!(p && p.tilesReady);
  }

  async function submitRecaptchaFrame(frame) {
    return await frameCommand(frame, { type: "CDC_APPLY_ACTIONS", actions: [], submitOnly: true }, 16000);
  }

  async function solveRecaptchaFrame(frame) {
    showStatus("Captcha Decoder: solving reCAPTCHA…", false);
    let lastHash = null;
    let unexpected = 0;
    for (let round = 0; round < 10; round++) {
      if (!document.documentElement.contains(frame) || !isVisible(frame)) {
        showStatus("Solved — CAPTCHA completed", false);
        return true;
      }
      await waitFrameTiles(frame);
      const image = await captureElement(frame);
      const h = hashString(image);
      if (lastHash !== null && h !== lastHash) unexpected = 0;
      lastHash = h;
      const res = await sendMessage({ type: "CDC_SOLVE", image, textMode: false, avoid: [] });
      if (!res || !res.ok) {
        if (res && res.modelNotReady) showStatus("Captcha Decoder: model is not downloaded yet. Open the Captcha Decoder app to finish the automatic model download.", true);
        else showStatus(`Captcha Decoder: ${(res && res.error) || "Solve failed"}`, true);
        return false;
      }
      const result = res.result || {};
      const actions = result.actions || (result.answer ? [result.answer] : []);
      const ans = result.answer || actions[0] || {};
      const act = String(ans.action || "").toLowerCase();
      const pts = act === "click" ? dedupePoints(ans.points) : [];
      if (pts.length > 0) {
        showStatus(`Captcha Decoder: selecting ${pts.length} tile(s)…`, false);
        await frameCommand(frame, { type: "CDC_APPLY_ACTIONS", actions: [{ ...ans, action: "click", points: pts }], autoSubmit: false }, 16000);
        await sleep(uniform(300, 600));
        continue;
      }
      if (act === "click") {
        showStatus("Captcha Decoder: checking reCAPTCHA…", false);
        const payload = await submitRecaptchaFrame(frame);
        await sleep(uniform(900, 1300));
        if (payload && payload.solved) { showStatus("Solved — CAPTCHA completed", false); return true; }
        if (!document.documentElement.contains(frame) || !isVisible(frame)) { showStatus("Solved — CAPTCHA completed", false); return true; }
        await waitFrameTiles(frame);
        continue;
      }
      unexpected++;
      if (unexpected >= 2) {
        const payload = await submitRecaptchaFrame(frame);
        await sleep(uniform(900, 1300));
        if (payload && payload.solved) { showStatus("Solved — CAPTCHA completed", false); return true; }
        if (!document.documentElement.contains(frame) || !isVisible(frame)) { showStatus("Solved — CAPTCHA completed", false); return true; }
        unexpected = 0;
      }
      await waitFrameTiles(frame);
    }
    showStatus("Captcha Decoder: clicked through CAPTCHA rounds", false);
    return true;
  }

  async function solveFrameElement(frame, force) {
    if (solving) return false;
    const fp = fingerprint(frame, "frame");
    if (!force && wasSeen(fp)) return false;
    if (!force) seen.set(fp, Date.now());
    solving = true;
    showStatus("Captcha Decoder: solving locally…", false);
    try {
      if (isCheckboxFrame(frame)) {
        for (let attempt = 0; attempt < 4; attempt++) {
          const payload = await frameCommand(frame, { type: "CDC_APPLY_ACTIONS", actions: [], checkboxOnly: true }, 5000);
          if (payload && payload.checkboxClicked) {
            await sleep(uniform(700, 1100));
            showStatus("Captcha Decoder: opened CAPTCHA challenge…", false);
            return true;
          }
          await sleep(uniform(450, 750));
        }
        seen.delete(fp);
        showStatus("Captcha Decoder: waiting for CAPTCHA checkbox…", false);
        return false;
      }
      if (isRecaptchaBframe(frame)) {
        return await solveRecaptchaFrame(frame);
      }
      let avoid = [];
      let lastHash = null;
      for (let round = 0; round < 5; round++) {
        if (!document.documentElement.contains(frame) || !isVisible(frame)) {
          showStatus("Solved — CAPTCHA completed", false);
          return true;
        }
        await waitFrameTiles(frame);
        const image = await captureElement(frame);
        const h = hashString(image);
        if (lastHash !== null && h !== lastHash) avoid = [];
        lastHash = h;
        const res = await sendMessage({ type: "CDC_SOLVE", image, textMode: false, avoid });
        if (!res || !res.ok) {
          if (res && res.modelNotReady) showStatus("Captcha Decoder: model is not downloaded yet. Open the Captcha Decoder app to finish the automatic model download.", true);
          else showStatus(`Captcha Decoder: ${(res && res.error) || "Solve failed"}`, true);
          return false;
        }
        const result = res.result || {};
        const actions = result.actions || (result.answer ? [result.answer] : []);
        if (result.answer) avoid.push(result.answer);
        const payload = await frameCommand(frame, { type: "CDC_APPLY_ACTIONS", actions }, 14000);
        await sleep(uniform(900, 1400));
        if ((payload && (payload.solved || payload.checkboxClicked)) || !document.documentElement.contains(frame) || !isVisible(frame)) {
          showStatus("Solved — CAPTCHA completed", false);
          return true;
        }
        if (round === 0) showStatus("Captcha Decoder: clicking through CAPTCHA…", false);
      }
      showStatus("Captcha Decoder: clicked through CAPTCHA rounds", false);
      return true;
    } catch (err) {
      showStatus(`Captcha Decoder: ${(err && err.message) || "failed"}`, true);
      return false;
    } finally {
      solving = false;
    }
  }

  async function solveImageElement(el, force) {
    if (solving) return false;
    const fp = fingerprint(el, "image");
    if (!force && wasSeen(fp)) return false;
    if (!force) seen.set(fp, Date.now());
    solving = true;
    showStatus("Captcha Decoder: solving locally…", false);
    try {
      const image = await captureElement(el);
      const res = await sendMessage({ type: "CDC_SOLVE", image, textMode: true });
      if (!res || !res.ok) {
        if (res && res.modelNotReady) {
          showStatus("Captcha Decoder: model is not downloaded yet. Open the Captcha Decoder app to finish the automatic model download.", true);
        } else {
          showStatus(`Captcha Decoder: ${(res && res.error) || "Solve failed"}`, true);
        }
        return false;
      }
      const result = res.result || {};
      const actions = result.actions || (result.answer ? [result.answer] : []);
      let filled = false;
      for (const action of actions) {
        if (!action) continue;
        if (action.action === "type" && action.text) {
          filled = (await typeTextHuman(String(action.text))) || filled;
        } else if (action.action === "click" && Array.isArray(action.points)) {
          const r = el.getBoundingClientRect();
          for (const p of action.points) {
            if (!Array.isArray(p)) continue;
            await humanClick(r.left + (Number(p[0]) / 1000) * r.width, r.top + (Number(p[1]) / 1000) * r.height);
          }
        }
      }
      if (filled && cfg.autoSubmit !== false) {
        await sleep(uniform(250, 450));
        const form = el.closest("form");
        const submit = form ? visibleSubmitButton(form) : null;
        if (submit) {
          const r = submit.getBoundingClientRect();
          await humanClick(r.left + r.width * uniform(0.35, 0.65), r.top + r.height * uniform(0.35, 0.65));
        }
      }
      showStatus(filled ? summarizeResult(result) : "CAPTCHA actions applied", false);
      return true;
    } catch (err) {
      showStatus(`Captcha Decoder: ${(err && err.message) || "failed"}`, true);
      return false;
    } finally {
      solving = false;
    }
  }

  function scan(force) {
    if (!force && !cfg.autoSolve) return;
    if (solving) return;
    const list = candidates();
    for (const cand of list) {
      if (!isVisible(cand.el)) continue;
      if (cand.kind === "grid") solveGridElement(cand.el, !!force);
      else if (cand.kind === "frame") solveFrameElement(cand.el, !!force);
      else solveImageElement(cand.el, !!force);
      return;
    }
  }

  async function refreshConfig() {
    const res = await sendMessage({ type: "CDC_GET_CONFIG" });
    if (res && res.ok && res.config) cfg = { ...cfg, ...res.config };
  }

  if (!IS_TOP) {
    function frameTilesReady() {
      if (document.querySelector("td.rc-imageselect-tile.rc-imageselect-dynamic-selected")) return false;
      const imgs = Array.from(document.querySelectorAll("td.rc-imageselect-tile img, .rc-image-tile-wrapper img"));
      if (!imgs.length) return true;
      return imgs.every((i) => i.complete && i.naturalWidth > 0);
    }

    async function waitForFrameTiles(ms) {
      const t0 = Date.now();
      let stable = 0;
      while (Date.now() - t0 < ms) {
        if (frameTilesReady()) {
          stable++;
          if (stable >= 3) return true;
        } else stable = 0;
        await sleep(200);
      }
      return false;
    }

    window.addEventListener("message", (event) => {
      if (!event || event.source !== window.parent) return;
      const data = event.data;
      if (!data || typeof data !== "object") return;
      if (data.source === "cdc-top" && data.type === "CDC_WAIT_TILES") {
        (async () => {
          const ready = await waitForFrameTiles(9000);
          try { window.parent.postMessage({ source: "cdc-frame", type: "CDC_TILES_READY", requestId: data.requestId, tilesReady: ready }, "*"); } catch (_) {}
        })();
        return;
      }
      if (data.source === "cdc-top" && data.type === "CDC_APPLY_ACTIONS") {
        (async () => {
          let checkboxClicked = false;
          let solved = false;
          let needsMore = false;
          let failed = false;
          try {
            if (data.checkboxOnly) {
              const checked = !!document.querySelector(".recaptcha-checkbox-checked, [aria-checked='true']");
              const cb = document.querySelector("#recaptcha-anchor, [role='checkbox'], input[type='checkbox'], #checkbox, [class*='checkbox' i], [class*='anchor' i]");
              if (cb && isVisible(cb) && !checked) {
                const r = cb.getBoundingClientRect();
                await humanClick(r.left + r.width * uniform(0.35, 0.65), r.top + r.height * uniform(0.35, 0.65));
                showStatus("Captcha Decoder: checkbox clicked", false);
              } else if (!checked) {
                await humanClick(window.innerWidth * uniform(0.12, 0.25), window.innerHeight * uniform(0.4, 0.6));
                showStatus("Captcha Decoder: checkbox clicked", false);
              }
              checkboxClicked = true;
            } else if (data.submitOnly) {
              if (cfg.autoSubmit !== false) await clickSubmitButton(document);
              await sleep(uniform(1100, 1500));
              const body = String(document.body && document.body.innerText || "").slice(0, 1500);
              const tiles = document.querySelectorAll("td.rc-imageselect-tile").length;
              needsMore = /new images|please also check/i.test(body);
              failed = /try again|incorrect|please select|select all matching/i.test(body);
              solved = !needsMore && !failed && (/verification complete|you are (verified|human)|success/i.test(body) || (tiles === 0 && body.trim().length < 300));
              await waitForFrameTiles(7000);
              showStatus(solved ? "Captcha Decoder: verification passed" : "Captcha Decoder: next round…", false);
            } else {
              await applyActions(data.actions || []);
              if (data.autoSubmit === false) {
                await sleep(uniform(200, 400));
                await waitForFrameTiles(9000);
              } else {
                await sleep(uniform(220, 420));
                if (cfg.autoSubmit !== false) await clickSubmitButton(document);
                await sleep(uniform(650, 950));
                const body = String(document.body && document.body.innerText || "").slice(0, 1200);
                if (/verification complete|you are (verified|human)|success|congratulations/i.test(body)) solved = true;
              }
              showStatus("Captcha Decoder: actions applied", false);
            }
          } catch (_) {
          } finally {
            try {
              window.parent.postMessage({ source: "cdc-frame", type: "CDC_ACTIONS_DONE", requestId: data.requestId, checkboxClicked, solved, needsMore, failed }, "*");
            } catch (_) {}
          }
        })();
      }
    });
  } else {
    window.addEventListener("message", (event) => {
      const data = event.data;
      if (!data || typeof data !== "object") return;
      if (data.source === "cdc-frame" && data.type === "CDC_STATUS" && typeof data.text === "string") {
        showStatus(data.text, !!data.isError);
      } else if (data.source === "cdc-frame" && data.type === "CDC_TILES_READY" && data.requestId) {
        const finish = pendingFrameDone.get(data.requestId);
        if (finish) finish({ tilesReady: !!data.tilesReady });
      } else if (data.source === "cdc-frame" && data.type === "CDC_ACTIONS_DONE" && data.requestId) {
        const finish = pendingFrameDone.get(data.requestId);
        if (finish) finish({ checkboxClicked: !!data.checkboxClicked, solved: !!data.solved, needsMore: !!data.needsMore, failed: !!data.failed });
      }
    });
    API.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
      if (!msg || msg.type !== "CDC_SOLVE_PAGE") return undefined;
      refreshConfig().then(() => {
        scan(true);
        sendResponse({ ok: true });
      }).catch(() => sendResponse({ ok: false }));
      return true;
    });
  }

  refreshConfig().then(() => {
    if (IS_TOP) {
      setTimeout(() => scan(false), 700);
      setInterval(() => scan(false), 1600);
      setInterval(() => refreshConfig(), 5000);
      try {
        const mo = new MutationObserver(() => {
          clearTimeout(scanTimer);
          scanTimer = setTimeout(() => scan(false), 350);
        });
        mo.observe(document.documentElement || document, { childList: true, subtree: true, attributes: true, attributeFilter: ["src", "style", "class"] });
      } catch (_) {}
    } else if (CAPTCHA_FRAME_RE.test(location.href)) {
      setTimeout(() => {
        try { window.parent.postMessage({ source: "cdc-frame", type: "CDC_FRAME_READY" }, "*"); } catch (_) {}
      }, 200);
    }
  });
})();
