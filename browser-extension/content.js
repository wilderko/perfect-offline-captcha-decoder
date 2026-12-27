(() => {
  "use strict";

  if (globalThis.__cdcCaptchaDecoderLoaded) return;
  globalThis.__cdcCaptchaDecoderLoaded = true;

  const HAS_BROWSER = typeof browser !== "undefined" && !!browser.runtime;
  const API = HAS_BROWSER ? browser : chrome;
  const IS_TOP = window === window.top;
  const CAPTCHA_IMG_RE = /(captcha|verifycode|verify[_-]?code|vcode|securimage|kcaptcha|recaptcha|hcaptcha|turnstile|security[_-]?code|auth[_-]?code|checkcode|验证码|kód)/i;
  const CAPTCHA_FRAME_RE = /(recaptcha|hcaptcha|turnstile|arkoselabs|funcaptcha|geetest|captcha)/i;

  let cfg = { autoSolve: true };
  let solving = false;
  let overlayHost = null;
  let overlayText = null;
  let currentStatus = "";
  const seen = new Map();
  let scanTimer = null;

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
    return new Promise((resolve) => setTimeout(resolve, ms));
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
      "position:fixed",
      "right:16px",
      "bottom:16px",
      "max-width:360px",
      "padding:10px 14px",
      "border-radius:12px",
      "background:#0b0f14",
      "color:#e6edf3",
      "border:1.5px solid #22c55e",
      "box-shadow:0 10px 30px rgba(0,0,0,.45)",
      "font:600 13px/1.35 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif",
      "display:none",
      "pointer-events:auto",
      "white-space:pre-wrap",
    ].join(";");
    box.textContent = "";
    root.appendChild(box);
    overlayText = box;
    (document.documentElement || document.body).appendChild(overlayHost);
  }

  function showStatus(text, isError) {
    currentStatus = text || "";
    if (IS_TOP) {
      ensureOverlay();
      if (!overlayText) return;
      if (!text) {
        overlayText.style.display = "none";
        return;
      }
      overlayText.style.display = "block";
      overlayText.style.borderColor = isError ? "#ef4444" : "#22c55e";
      overlayText.textContent = text;
      clearTimeout(showStatus._timer);
      if (!isError) {
        showStatus._timer = setTimeout(() => {
          if (overlayText) overlayText.style.display = "none";
        }, 4500);
      }
    } else if (window.parent && window.parent !== window) {
      try {
        window.parent.postMessage({ source: "cdc-frame", type: "CDC_STATUS", text, isError: !!isError }, "*");
      } catch (_) {}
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
      .filter((v) => typeof v === "string")
      .join(" ");
    return CAPTCHA_IMG_RE.test(hay);
  }

  function isCaptchaFrame(frame) {
    if (!frame || insideOverlay(frame)) return false;
    const r = frame.getBoundingClientRect();
    if (r.width < 60 || r.height < 40) return false;
    const hay = [frame.src, frame.id, frame.name, frame.title, frame.getAttribute("aria-label"), frame.getAttribute("data-sitekey")]
      .filter((v) => typeof v === "string")
      .join(" ");
    if (!CAPTCHA_FRAME_RE.test(hay)) return false;
    return isVisible(frame);
  }

  function candidates() {
    const out = [];
    const frames = Array.from(document.querySelectorAll("iframe")).filter(isCaptchaFrame);
    for (const f of frames) out.push({ el: f, kind: "frame" });
    const imgs = Array.from(document.querySelectorAll("img, canvas")).filter((el) => {
      if (el.tagName === "IMG") return isCaptchaImage(el);
      if (!isVisible(el) || insideOverlay(el)) return false;
      const hay = [el.id, el.className, el.getAttribute("aria-label"), el.closest("form")?.id, el.closest("form")?.className]
        .filter((v) => typeof v === "string")
        .join(" ");
      return /captcha|verify|vcode/i.test(hay) && el.getBoundingClientRect().width >= 80 && el.getBoundingClientRect().height >= 25;
    });
    for (const el of imgs) out.push({ el, kind: "image" });
    const r = (x) => x.getBoundingClientRect();
    out.sort((a, b) => (r(b.el).width * r(b.el).height) - (r(a.el).width * r(a.el).height));
    return out;
  }

  function fingerprint(el, kind) {
    const r = el.getBoundingClientRect();
    const src = el.tagName === "IFRAME" ? el.src : (el.src || el.currentSrc || el.id || "");
    return [kind, Math.round(r.left), Math.round(r.top), Math.round(r.width), Math.round(r.height), String(src).slice(0, 160)].join("|");
  }

  function wasSeen(fp) {
    const t = seen.get(fp);
    if (t && Date.now() - t < 12000) return true;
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
    const r0 = el.getBoundingClientRect();
    const fullyVisible = r0.top >= 0 && r0.left >= 0 && r0.bottom <= window.innerHeight && r0.right <= window.innerWidth;
    if (!fullyVisible) {
      try { el.scrollIntoView({ block: "center", inline: "center", behavior: "instant" }); } catch (_) {}
      await sleep(180);
    }
    return cropRectBase64(el.getBoundingClientRect());
  }

  function isUsableInput(el) {
    if (!el || !el.isConnected) return false;
    if (el.disabled || el.readOnly) return false;
    if (el.type && !["text", "search", "tel", "email", ""].includes(String(el.type).toLowerCase())) return false;
    const r = el.getBoundingClientRect();
    return r.width > 20 && r.height > 10;
  }

  function findInputNear(el) {
    const form = el.closest && el.closest("form");
    if (form) {
      const inputs = Array.from(form.querySelectorAll("input, textarea")).filter(isUsableInput);
      if (inputs.length) {
        const captchaNamed = inputs.find((i) => /captcha|verify|code|vcode/i.test(`${i.name} ${i.id} ${i.placeholder}`));
        return captchaNamed || inputs[0];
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
    let best = null;
    let bestD = Infinity;
    const r = el.getBoundingClientRect();
    const cx = r.left + r.width / 2;
    const cy = r.top + r.height / 2;
    for (const i of all) {
      const ir = i.getBoundingClientRect();
      const d = Math.hypot(ir.left + ir.width / 2 - cx, ir.top + ir.height / 2 - cy);
      if (d < bestD) { bestD = d; best = i; }
    }
    return bestD < 900 ? best : null;
  }

  function setNativeValue(el, value) {
    const proto = el.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const desc = Object.getOwnPropertyDescriptor(proto, "value");
    if (desc && desc.set) desc.set.call(el, value);
    else el.value = value;
    el.dispatchEvent(new Event("input", { bubbles: true }));
    el.dispatchEvent(new Event("change", { bubbles: true }));
    el.dispatchEvent(new KeyboardEvent("keyup", { bubbles: true, key: "Unidentified" }));
  }

  function fillInput(el, text) {
    const input = findInputNear(el);
    if (!input) return false;
    try { input.focus(); } catch (_) {}
    setNativeValue(input, text);
    try {
      input.style.outline = "2px solid #22c55e";
      setTimeout(() => { input.style.outline = ""; }, 2200);
    } catch (_) {}
    return true;
  }

  function fireMouse(target, type, x, y, buttons) {
    const opts = {
      bubbles: true,
      cancelable: true,
      composed: true,
      view: window,
      clientX: x,
      clientY: y,
      screenX: x,
      screenY: y,
      button: 0,
      buttons: buttons === undefined ? (type.includes("down") ? 1 : 0) : buttons,
    };
    try {
      if (typeof PointerEvent === "function") {
        target.dispatchEvent(new PointerEvent(type.replace("mouse", "pointer"), { ...opts, pointerId: 1, pointerType: "mouse", isPrimary: true }));
      }
    } catch (_) {}
    target.dispatchEvent(new MouseEvent(type, opts));
  }

  function clickAt(x, y) {
    const target = document.elementFromPoint(x, y) || document.body || document.documentElement;
    fireMouse(target, "mouseover", x, y, 0);
    fireMouse(target, "mousemove", x, y, 0);
    fireMouse(target, "mousedown", x, y, 1);
    fireMouse(target, "mouseup", x, y, 0);
    fireMouse(target, "click", x, y, 0);
  }

  async function dragFromTo(x1, y1, x2, y2) {
    const start = document.elementFromPoint(x1, y1) || document.body || document.documentElement;
    fireMouse(start, "mouseover", x1, y1, 0);
    fireMouse(start, "mousemove", x1, y1, 0);
    fireMouse(start, "mousedown", x1, y1, 1);
    const steps = 18;
    for (let i = 1; i <= steps; i++) {
      const t = i / steps;
      const x = x1 + (x2 - x1) * t;
      const y = y1 + (y2 - y1) * t;
      const target = document.elementFromPoint(x, y) || document;
      fireMouse(target, "mousemove", x, y, 1);
      await sleep(14);
    }
    const end = document.elementFromPoint(x2, y2) || document;
    fireMouse(end, "mouseup", x2, y2, 0);
    fireMouse(end, "click", x2, y2, 0);
  }

  function toPx(point) {
    if (!Array.isArray(point) || point.length < 2) return null;
    return [Number(point[0]) / 1000 * window.innerWidth, Number(point[1]) / 1000 * window.innerHeight];
  }

  async function typeText(text) {
    if (!text) return;
    let target = document.activeElement;
    if (!isUsableInput(target) && !(target && target.isContentEditable)) {
      target = Array.from(document.querySelectorAll("input, textarea, [contenteditable='true']"))
        .find((el) => isVisible(el) && (!el.type || ["text", "search", "tel", ""].includes(String(el.type).toLowerCase())));
    }
    if (!target) return;
    try { target.focus(); } catch (_) {}
    if (target.isContentEditable) {
      target.textContent = text;
      target.dispatchEvent(new InputEvent("input", { bubbles: true, data: text, inputType: "insertText" }));
    } else {
      setNativeValue(target, text);
    }
  }

  async function applyAction(action) {
    if (!action || typeof action !== "object") return;
    const kind = String(action.action || "").toLowerCase();
    if (kind === "type") {
      await typeText(String(action.text || ""));
      return;
    }
    if (kind === "click" && Array.isArray(action.points)) {
      for (const p of action.points) {
        const xy = toPx(p);
        if (!xy) continue;
        clickAt(xy[0], xy[1]);
        await sleep(180);
      }
      return;
    }
    if (kind === "drag" && Array.isArray(action.drags)) {
      for (const d of action.drags) {
        const a = toPx(d && d.from);
        const b = toPx(d && d.to);
        if (a && b) { await dragFromTo(a[0], a[1], b[0], b[1]); await sleep(250); }
      }
      return;
    }
    if (kind === "slide") {
      const a = toPx(action.handle || action.from);
      const b = toPx(action.to);
      if (a && b) await dragFromTo(a[0], a[1], b[0], b[1]);
      return;
    }
    if (kind === "hold") {
      const a = toPx(action.press || action.from);
      if (!a) return;
      const target = document.elementFromPoint(a[0], a[1]) || document.body;
      fireMouse(target, "mousedown", a[0], a[1], 1);
      await sleep(1400);
      const b = toPx(action.to) || a;
      fireMouse(document.elementFromPoint(b[0], b[1]) || target, "mouseup", b[0], b[1], 0);
    }
  }

  async function applyActions(actions) {
    const list = Array.isArray(actions) ? actions : (actions ? [actions] : []);
    for (const action of list) {
      await applyAction(action);
      await sleep(120);
    }
  }

  function summarizeResult(result) {
    const answer = (result && result.answer) || {};
    if (answer.action === "type" && answer.text) return `Solved: ${answer.text}`;
    if (answer.action) return `Solved: ${answer.action} (${result.engine || result.model || "local"})`;
    return "Solved";
  }

  async function solveElement(cand, force) {
    if (solving) return false;
    const { el, kind } = cand;
    const fp = fingerprint(el, kind);
    if (!force && wasSeen(fp)) return false;
    if (!force) seen.set(fp, Date.now());
    solving = true;
    showStatus("Captcha Decoder: solving locally…", false);
    try {
      const image = await captureElement(el);
      const res = await sendMessage({ type: "CDC_SOLVE", image, textMode: kind === "image" });
      if (!res || !res.ok) {
        const msg = (res && res.error) || "Solve failed";
        if (res && res.modelNotReady) {
          showStatus("Captcha Decoder: model is not downloaded yet. Open the Captcha Decoder app to finish the automatic model download.", true);
        } else {
          showStatus(`Captcha Decoder: ${msg}`, true);
        }
        return false;
      }
      const result = res.result || {};
      const actions = result.actions || (result.answer ? [result.answer] : []);
      if (kind === "frame") {
        try {
          el.contentWindow.postMessage({ source: "cdc-top", type: "CDC_APPLY_ACTIONS", actions }, "*");
        } catch (_) {}
        showStatus(summarizeResult(result), false);
        return true;
      }
      let filled = false;
      for (const action of actions) {
        if (action && action.action === "type" && action.text) {
          filled = fillInput(el, String(action.text)) || filled;
        } else if (action && action.action === "click" && Array.isArray(action.points)) {
          const r = el.getBoundingClientRect();
          for (const p of action.points) {
            if (!Array.isArray(p)) continue;
            const x = r.left + (Number(p[0]) / 1000) * r.width;
            const y = r.top + (Number(p[1]) / 1000) * r.height;
            clickAt(x, y);
            await sleep(160);
          }
        }
      }
      showStatus(filled ? summarizeResult(result) : summarizeResult(result), false);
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
      solveElement(cand, !!force);
      return;
    }
  }

  async function refreshConfig() {
    const res = await sendMessage({ type: "CDC_GET_CONFIG" });
    if (res && res.ok && res.config) cfg = { ...cfg, ...res.config };
  }

  if (!IS_TOP) {
    window.addEventListener("message", (event) => {
      if (!event || event.source !== window.parent) return;
      const data = event.data;
      if (!data || typeof data !== "object") return;
      if (data.source === "cdc-top" && data.type === "CDC_APPLY_ACTIONS") {
        applyActions(data.actions).then(() => showStatus("Captcha Decoder: actions applied", false)).catch(() => {});
      }
    });
  } else {
    window.addEventListener("message", (event) => {
      const data = event.data;
      if (!data || typeof data !== "object") return;
      if (data.source === "cdc-frame" && data.type === "CDC_STATUS" && typeof data.text === "string") {
        showStatus(data.text, !!data.isError);
      }
    });
    window.addEventListener("message", (event) => {
      const data = event.data;
      if (!data || data.source !== "cdc-frame" || data.type !== "CDC_REQUEST_RECT") return;
      const r = event.source === window.parent ? null : null;
      void r;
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
