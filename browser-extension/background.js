"use strict";

/**
 * Cross-browser MV3 background script (Chrome/Brave/Edge/Vivaldi service worker
 * and Firefox/LibreWolf event page).  Talks only to loopback and never uploads
 * images, pages or settings anywhere.
 */

const APP_ID = "captchadecoder";
const DEFAULT_CFG = {
  serverUrl: "http://127.0.0.1:8790",
  autoSolve: true,
  humanize: true,
  autoSubmit: true,
};
const FALLBACK_PORTS = [8790, 8791, 8792, 8793, 8794];
const HAS_BROWSER = typeof browser !== "undefined" && !!browser.runtime;
const API = HAS_BROWSER ? browser : chrome;
let lastDiscoveredBase = null;
let lastDiscoveredAt = 0;

function normalizeLoopbackOrigin(raw) {
  try {
    const u = new URL(String(raw || "").trim());
    if (u.protocol !== "http:" && u.protocol !== "https:") return null;
    if (u.username || u.password) return null;
    const host = u.hostname.toLowerCase();
    if (host !== "127.0.0.1" && host !== "localhost" && host !== "::1" && host !== "[::1]") return null;
    return u.origin;
  } catch (_) {
    return null;
  }
}

function getConfig() {
  if (HAS_BROWSER && browser.storage && browser.storage.local) {
    return browser.storage.local.get(DEFAULT_CFG).then((res) => ({ ...DEFAULT_CFG, ...(res || {}) }));
  }
  return new Promise((resolve) => {
    chrome.storage.local.get(DEFAULT_CFG, (res) => resolve({ ...DEFAULT_CFG, ...(res || {}) }));
  });
}

async function setConfig(patch) {
  const clean = {};
  if (patch && typeof patch.autoSolve === "boolean") clean.autoSolve = patch.autoSolve;
  if (patch && typeof patch.humanize === "boolean") clean.humanize = patch.humanize;
  if (patch && typeof patch.autoSubmit === "boolean") clean.autoSubmit = patch.autoSubmit;
  if (patch && typeof patch.serverUrl === "string" && normalizeLoopbackOrigin(patch.serverUrl)) {
    clean.serverUrl = normalizeLoopbackOrigin(patch.serverUrl);
  }
  if (HAS_BROWSER && browser.storage && browser.storage.local) {
    await browser.storage.local.set(clean);
  } else {
    await new Promise((resolve) => chrome.storage.local.set(clean, resolve));
  }
  return { ...(await getConfig()), ...clean };
}

async function fetchWithTimeout(url, options, timeoutMs) {
  const ctrl = typeof AbortController !== "undefined" ? new AbortController() : null;
  const timer = ctrl ? setTimeout(() => ctrl.abort(), timeoutMs) : null;
  try {
    return await fetch(url, ctrl ? { ...options, signal: ctrl.signal } : options);
  } finally {
    if (timer) clearTimeout(timer);
  }
}

async function probeBootstrap(base, timeoutMs) {
  try {
    const resp = await fetchWithTimeout(`${base}/api/bootstrap`, { method: "GET" }, timeoutMs || 1800);
    if (!resp.ok) return { ok: false, status: resp.status };
    const data = await resp.json().catch(() => null);
    if (!data || data.app_id !== APP_ID) return { ok: false, foreignApp: true };
    return { ok: true, base, data };
  } catch (err) {
    return { ok: false, error: err };
  }
}

async function resolveActiveBaseUrl(cfg, overrideUrl) {
  const configured = normalizeLoopbackOrigin((overrideUrl && { serverUrl: overrideUrl }) || cfg.serverUrl || DEFAULT_CFG.serverUrl)
    || DEFAULT_CFG.serverUrl;
  const direct = await probeBootstrap(configured, 1800);
  if (direct.ok) {
    lastDiscoveredBase = configured;
    lastDiscoveredAt = Date.now();
    return { base: configured, data: direct.data, autoDiscovered: false };
  }
  if (lastDiscoveredBase && lastDiscoveredBase !== configured && Date.now() - lastDiscoveredAt < 15000) {
    const cached = await probeBootstrap(lastDiscoveredBase, 1200);
    if (cached.ok) return { base: lastDiscoveredBase, data: cached.data, autoDiscovered: true };
  }
  const candidates = FALLBACK_PORTS.map((p) => `http://127.0.0.1:${p}`).filter((u) => u !== configured);
  const results = await Promise.all(candidates.map((u) => probeBootstrap(u, 1000)));
  const hit = results.find((r) => r && r.ok);
  if (hit) {
    lastDiscoveredBase = hit.base;
    lastDiscoveredAt = Date.now();
    return { base: hit.base, data: hit.data, autoDiscovered: true };
  }
  throw new Error(
    `Captcha Decoder desktop app is not running at ${configured} (checked ports 8790–8794). Start Perfect Offline Captcha Decoder first.`
  );
}

function setBadge(tabId, text, color) {
  try {
    if (!API.action) return;
    if (typeof tabId === "number" && tabId >= 0) {
      if (API.action.setBadgeText) API.action.setBadgeText({ tabId, text });
      if (API.action.setBadgeBackgroundColor) API.action.setBadgeBackgroundColor({ tabId, color: color || "#22c55e" });
    } else {
      if (API.action.setBadgeText) API.action.setBadgeText({ text });
      if (API.action.setBadgeBackgroundColor) API.action.setBadgeBackgroundColor({ color: color || "#22c55e" });
    }
  } catch (_) {}
}

function captureVisibleTab() {
  if (HAS_BROWSER && browser.tabs && browser.tabs.captureVisibleTab) {
    return browser.tabs.captureVisibleTab(null, { format: "png" });
  }
  return new Promise((resolve, reject) => {
    chrome.tabs.captureVisibleTab(null, { format: "png" }, (dataUrl) => {
      if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
      else resolve(dataUrl);
    });
  });
}

function sendTabMessage(tabId, payload) {
  if (HAS_BROWSER && browser.tabs && browser.tabs.sendMessage) {
    return browser.tabs.sendMessage(tabId, payload);
  }
  return new Promise((resolve, reject) => {
    chrome.tabs.sendMessage(tabId, payload, (res) => {
      if (chrome.runtime.lastError) reject(new Error(chrome.runtime.lastError.message));
      else resolve(res);
    });
  });
}

async function apiJson(base, path, method, body, timeoutMs) {
  const opts = { method: method || "GET", headers: { "Content-Type": "application/json" } };
  if (body !== undefined) opts.body = JSON.stringify(body);
  const resp = await fetchWithTimeout(`${base}${path}`, opts, timeoutMs || 120000);
  const data = await resp.json().catch(() => ({}));
  if (!resp.ok) {
    const err = new Error(data.error || `HTTP ${resp.status}`);
    err.status = resp.status;
    err.modelNotReady = !!data.model_not_ready;
    throw err;
  }
  return data;
}

function setupContextMenu() {
  try {
    if (!API.contextMenus || !API.contextMenus.create) return;
    const create = () => {
      try {
        API.contextMenus.create({
          id: "cdc-solve-page",
          title: "Solve CAPTCHA with Captcha Decoder (100% Offline)",
          contexts: ["page", "image", "frame"],
        }, () => { void (chrome.runtime && chrome.runtime.lastError); });
      } catch (_) {}
    };
    if (HAS_BROWSER && browser.contextMenus.removeAll) browser.contextMenus.removeAll().then(create, create);
    else if (chrome.contextMenus.removeAll) chrome.contextMenus.removeAll(create);
  } catch (_) {}
}

if (API.runtime && API.runtime.onInstalled) API.runtime.onInstalled.addListener(setupContextMenu);
if (API.runtime && API.runtime.onStartup) API.runtime.onStartup.addListener(setupContextMenu);

if (API.contextMenus && API.contextMenus.onClicked) {
  API.contextMenus.onClicked.addListener(async (info, tab) => {
    if (info.menuItemId !== "cdc-solve-page" || !tab || typeof tab.id !== "number") return;
    try {
      await sendTabMessage(tab.id, { type: "CDC_SOLVE_PAGE", force: true });
    } catch (_) {
      setBadge(tab.id, "!", "#ef4444");
    }
  });
}

function isTrustedSender(sender) {
  if (!sender) return true;
  if (sender.id && API.runtime && API.runtime.id && sender.id !== API.runtime.id) return false;
  return true;
}

async function handleMessage(msg, sender) {
  if (!isTrustedSender(sender)) return { ok: false, error: "Untrusted message sender." };
  const cfg = await getConfig();

  if (msg.type === "CDC_GET_CONFIG") {
    return { ok: true, config: cfg };
  }
  if (msg.type === "CDC_SET_CONFIG") {
    const next = await setConfig(msg.config || {});
    return { ok: true, config: next };
  }
  if (msg.type === "CDC_HEALTH") {
    try {
      const resolved = await resolveActiveBaseUrl(cfg, msg.serverUrl || "");
      const data = resolved.data || {};
      const model = data.model || {};
      return {
        ok: true,
        online: true,
        base: resolved.base,
        autoDiscovered: !!resolved.autoDiscovered,
        version: data.version || "",
        modelId: model.id || "",
        modelInstalled: !!model.installed,
        download: model.download || {},
        models: model.models || [],
      };
    } catch (err) {
      return { ok: false, online: false, error: (err && err.message) || "Captcha Decoder is not running." };
    }
  }
  if (msg.type === "CDC_DOWNLOAD_MODEL") {
    try {
      const resolved = await resolveActiveBaseUrl(cfg, msg.serverUrl || "");
      const result = await apiJson(resolved.base, "/api/models/download", "POST", msg.modelId ? { id: msg.modelId } : {}, 30000);
      return { ok: true, base: resolved.base, ...result };
    } catch (err) {
      return { ok: false, error: (err && err.message) || "Could not start model download." };
    }
  }
  if (msg.type === "CDC_HUMANIZE") {
    try {
      const from = Array.isArray(msg.from) ? msg.from : null;
      const to = Array.isArray(msg.to) ? msg.to : null;
      if (!from || !to || from.length !== 2 || to.length !== 2) return { ok: false, error: "bad points" };
      if (!cfg.humanize) return { ok: false, error: "humanize disabled" };
      const base = lastDiscoveredBase && Date.now() - lastDiscoveredAt < 60000
        ? lastDiscoveredBase
        : (normalizeLoopbackOrigin(cfg.serverUrl) || DEFAULT_CFG.serverUrl);
      const result = await apiJson(base, "/api/humanize", "POST", {
        from: [Number(from[0]), Number(from[1])],
        to: [Number(to[0]), Number(to[1])],
        speed: msg.speed || "human",
      }, 1800);
      return { ok: true, points: result.points || [], engine: result.engine || "" };
    } catch (err) {
      return { ok: false, error: (err && err.message) || "humanizer unavailable" };
    }
  }
  if (msg.type === "CDC_CAPTURE_VISIBLE") {
    try {
      const dataUrl = await captureVisibleTab();
      return { ok: true, dataUrl };
    } catch (err) {
      return { ok: false, error: (err && err.message) || "Capture failed." };
    }
  }
  if (msg.type === "CDC_SOLVE") {
    if (typeof msg.image !== "string" || !msg.image) return { ok: false, error: "Missing image." };
    try {
      const resolved = await resolveActiveBaseUrl(cfg, msg.serverUrl || "");
      if (sender && sender.tab && typeof sender.tab.id === "number") {
        setBadge(sender.tab.id, "…", "#3b82f6");
      }
      const result = await apiJson(resolved.base, "/api/solve", "POST", {
        image: msg.image,
        text_mode: !!msg.textMode,
        avoid: Array.isArray(msg.avoid) ? msg.avoid.slice(0, 32) : [],
      }, 180000);
      if (sender && sender.tab && typeof sender.tab.id === "number") {
        const ans = result.answer || {};
        setBadge(sender.tab.id, ans.action === "type" ? "✓" : "✓", "#22c55e");
      }
      return { ok: true, base: resolved.base, result };
    } catch (err) {
      if (sender && sender.tab && typeof sender.tab.id === "number") {
        setBadge(sender.tab.id, "!", "#ef4444");
      }
      return {
        ok: false,
        error: (err && err.message) || "Solve failed.",
        modelNotReady: !!(err && err.modelNotReady),
      };
    }
  }
  if (msg.type === "CDC_SOLVE_PAGE") {
    let tab = sender && sender.tab;
    if (!tab || typeof tab.id !== "number") {
      try {
        const tabs = HAS_BROWSER
          ? await browser.tabs.query({ active: true, currentWindow: true })
          : await new Promise((resolve) => chrome.tabs.query({ active: true, currentWindow: true }, resolve));
        tab = tabs && tabs[0];
      } catch (_) {}
    }
    if (!tab || typeof tab.id !== "number") return { ok: false, error: "No active tab." };
    try {
      await sendTabMessage(tab.id, { type: "CDC_SOLVE_PAGE", force: true });
      return { ok: true };
    } catch (err) {
      return { ok: false, error: "Cannot access this page (restricted browser page)." };
    }
  }
  return { ok: false, error: "Unknown message type." };
}

if (HAS_BROWSER && browser.runtime && browser.runtime.onMessage) {
  browser.runtime.onMessage.addListener((msg, sender) => {
    if (!msg || typeof msg.type !== "string") return undefined;
    return handleMessage(msg, sender);
  });
} else {
  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (!msg || typeof msg.type !== "string") return false;
    handleMessage(msg, sender)
      .then(sendResponse)
      .catch((err) => sendResponse({ ok: false, error: (err && err.message) || "Error" }));
    return true;
  });
}
