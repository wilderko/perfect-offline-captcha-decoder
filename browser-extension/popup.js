"use strict";

const HAS_BROWSER = typeof browser !== "undefined" && !!browser.runtime;
const API = HAS_BROWSER ? browser : chrome;

const statusDot = document.getElementById("statusDot");
const statusText = document.getElementById("statusText");
const modelName = document.getElementById("modelName");
const progressBar = document.getElementById("progressBar");
const progressText = document.getElementById("progressText");
const downloadBtn = document.getElementById("downloadBtn");
const autoSolve = document.getElementById("autoSolve");
const humanize = document.getElementById("humanize");
const autoSubmit = document.getElementById("autoSubmit");
const solveBtn = document.getElementById("solveBtn");
const refreshBtn = document.getElementById("refreshBtn");
const serverUrl = document.getElementById("serverUrl");
const footerText = document.getElementById("footerText");

function send(msg) {
  if (HAS_BROWSER && browser.runtime && browser.runtime.sendMessage) return browser.runtime.sendMessage(msg);
  return new Promise((resolve) => {
    chrome.runtime.sendMessage(msg, (res) => {
      if (chrome.runtime.lastError) resolve({ ok: false, error: chrome.runtime.lastError.message });
      else resolve(res || { ok: false, error: "No response" });
    });
  });
}

function setStatus(kind, text) {
  statusDot.className = "dot " + (kind || "");
  statusText.textContent = text;
}

function renderModel(model, download) {
  if (!model) {
    modelName.textContent = "—";
    progressBar.style.width = "0%";
    progressText.textContent = "—";
    downloadBtn.hidden = true;
    return;
  }
  modelName.textContent = model;
  const st = download || {};
  if (st.status === "downloading" || st.status === "verifying") {
    const pct = Math.max(0, Math.min(100, Number(st.percent || 0)));
    progressBar.style.width = pct + "%";
    progressText.textContent = `${st.status} ${pct.toFixed(1)}% ${st.file || ""}`.trim();
    downloadBtn.hidden = true;
  } else if (st.status === "error") {
    progressBar.style.width = "0%";
    progressText.textContent = st.error || "Download error";
    downloadBtn.hidden = false;
  } else if (st.status === "ready") {
    progressBar.style.width = "100%";
    progressText.textContent = "Ready · 100% offline";
    downloadBtn.hidden = true;
  } else {
    progressBar.style.width = "0%";
    progressText.textContent = "Not downloaded yet";
    downloadBtn.hidden = false;
  }
}

async function refresh() {
  setStatus("busy", "Checking local app…");
  const health = await send({ type: "CDC_HEALTH", serverUrl: serverUrl.value });
  if (!health || !health.ok) {
    setStatus("err", (health && health.error) || "Captcha Decoder app is not running.");
    footerText.textContent = "Start the Captcha Decoder desktop app to use the extension.";
    renderModel(health && health.modelId, null);
    return;
  }
  setStatus("ok", `Connected · ${health.base}${health.autoDiscovered ? " (auto)" : ""}`);
  footerText.textContent = `Local model: ${health.modelInstalled ? "ready" : "downloading / not ready"} · v${health.version || "?"}`;
  renderModel(health.modelId, health.download);
  if (!health.modelInstalled && health.download && health.download.status === "idle") {
    downloadBtn.hidden = false;
  }
}

async function init() {
  const cfg = await send({ type: "CDC_GET_CONFIG" });
  if (cfg && cfg.ok && cfg.config) {
    autoSolve.checked = !!cfg.config.autoSolve;
    humanize.checked = cfg.config.humanize !== false;
    autoSubmit.checked = cfg.config.autoSubmit !== false;
    serverUrl.value = cfg.config.serverUrl || "http://127.0.0.1:8790";
  }
  await refresh();
  setInterval(refresh, 1200);
}

autoSolve.addEventListener("change", async () => {
  await send({ type: "CDC_SET_CONFIG", config: { autoSolve: autoSolve.checked } });
});
humanize.addEventListener("change", async () => {
  await send({ type: "CDC_SET_CONFIG", config: { humanize: humanize.checked } });
});
autoSubmit.addEventListener("change", async () => {
  await send({ type: "CDC_SET_CONFIG", config: { autoSubmit: autoSubmit.checked } });
});

serverUrl.addEventListener("change", async () => {
  const res = await send({ type: "CDC_SET_CONFIG", config: { serverUrl: serverUrl.value } });
  if (res && res.ok) await refresh();
  else setStatus("err", "Only http://127.0.0.1 or http://localhost is allowed.");
});

downloadBtn.addEventListener("click", async () => {
  downloadBtn.disabled = true;
  const res = await send({ type: "CDC_DOWNLOAD_MODEL" });
  downloadBtn.disabled = false;
  if (!res || !res.ok) setStatus("err", (res && res.error) || "Download failed to start.");
  await refresh();
});

solveBtn.addEventListener("click", async () => {
  solveBtn.disabled = true;
  const res = await send({ type: "CDC_SOLVE_PAGE" });
  solveBtn.disabled = false;
  if (!res || !res.ok) setStatus("err", (res && res.error) || "Cannot solve this page.");
});

refreshBtn.addEventListener("click", refresh);

init();
