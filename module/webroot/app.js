"use strict";
const MODULE = "/data/adb/modules/teesim_keybox_helper";
const LIMIT = 1024 * 1024;
const $ = (id) => document.getElementById(id);
let selected = null;
let busy = false;
const quote = (s) => "'" + String(s).replace(/'/g, "'\\''") + "'";

function exec(argv) {
  return new Promise((resolve, reject) => {
    if (!window.ksu || typeof window.ksu.exec !== "function") {
      reject(new Error("请从 ReSukiSU 的模块页面打开此界面。")); return;
    }
    const callback = "teehelper_" + Math.random().toString(36).slice(2);
    window[callback] = (errno, stdout) => {
      delete window[callback];
      if (Number(errno) !== 0) reject(new Error("操作未完成，请稍后重试。"));
      else resolve(String(stdout || "").trim());
    };
    try { window.ksu.exec(argv.map(quote).join(" "), "{}", callback); }
    catch (e) { delete window[callback]; reject(new Error("无法连接模块，请重新打开页面。")); }
  });
}
function setBusy(value) {
  busy = value;
  $("choose").disabled = value;
  $("refresh").disabled = value;
  $("import").disabled = value || !selected;
}
function message(text, kind = "") {
  $("result").textContent = text;
  $("result").className = "result " + kind;
  $("result").hidden = false;
}
function renderStatus(status) {
  $("expiry").textContent = status.currentEcExpiryLocal || "暂不可用";
  $("remind").textContent = status.remindFromLocal || "暂不可用";
}
async function refresh() {
  if (busy) return;
  setBusy(true);
  try {
    const result = JSON.parse(await exec([MODULE + "/run.sh", "ui-status"]));
    if (!result.ok) throw new Error(result.message || "状态读取失败，请稍后重试。");
    renderStatus(result.status);
  } catch (e) { message(e.message, "error"); }
  finally { setBusy(false); }
}
$("choose").addEventListener("click", () => { if (!busy) $("file").click(); });
$("file").addEventListener("change", () => {
  const file = $("file").files[0];
  if (!file) return;
  selected = null;
  $("filename").textContent = file.name;
  if (!/\.xml$/i.test(file.name)) message("请选择 XML 格式的 keybox 文件。", "error");
  else if (!file.size || file.size > LIMIT) message("文件必须非空且不超过 1 MiB。", "error");
  else { selected = file; $("result").hidden = true; }
  setBusy(false);
});
$("refresh").addEventListener("click", refresh);
$("import").addEventListener("click", async () => {
  if (busy || !selected) return;
  setBusy(true);
  let token = null;
  try {
    message("正在校验并导入，请保持页面打开…");
    const bytes = new Uint8Array(await selected.arrayBuffer());
    if (!bytes.length || bytes.length > LIMIT) throw new Error("文件大小异常，请重新选择。");
    token = await exec([MODULE + "/ui.sh", "begin"]);
    if (!/^import\.[A-Za-z0-9]{6,32}$/.test(token)) throw new Error("文件暂存失败，请重试。");
    // Encode independent small chunks to stay below the native shell argument
    // limit. File names and XML never become shell syntax or log output.
    for (let offset = 0; offset < bytes.length; offset += 16384) {
      const chunk = bytes.subarray(offset, offset + 16384);
      let binary = "";
      for (const byte of chunk) binary += String.fromCharCode(byte);
      await exec([MODULE + "/ui.sh", "append", token, btoa(binary)]);
    }
    const result = JSON.parse(await exec([MODULE + "/ui.sh", "import", token]));
    token = null; // ui.sh removes its private temporary file on every result.
    if (result.status) renderStatus(result.status);
    message(result.message || "操作未完成，请重试。", result.ok ? "success" : "error");
    if (result.ok) { selected = null; $("file").value = ""; $("filename").textContent = "尚未选择文件"; }
  } catch (e) { message(e.message, "error"); }
  finally {
    if (token && /^import\.[A-Za-z0-9]{6,32}$/.test(token)) {
      try { await exec([MODULE + "/ui.sh", "discard", token]); } catch (e) { /* private uploads expire on the next upload */ }
    }
    setBusy(false);
  }
});
refresh();
