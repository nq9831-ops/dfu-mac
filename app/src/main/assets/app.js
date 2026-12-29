/* DFU Mac WebView UI 脚本：
 * window.DFU 是 Java 桥（MainActivity.Bridge），页面通过 api() 与 Core 的 JSON API 通信。
 */
const $ = id => document.getElementById(id);
const fmt = n => { if (n == null) return "?"; const u = ["B","KB","MB","GB","TB"]; let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; } return n.toFixed(i > 2 ? 2 : 0) + " " + u[i]; };
const esc = s => String(s ?? "").replace(/[&<>"]/g, c => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]));

// window.DFU 是 Java 桥接（MainActivity.Bridge）
async function api(path, body) {
  const j = JSON.parse(DFU.call(body ? "POST" : "GET", path, body ? JSON.stringify(body) : ""));
  if (j.error) throw new Error(j.error);
  return j;
}

let logNext = 0, logText = "", loadedFwFor = null, lastState = null;

function renderDevice(s) {
  const d = s.device, usb = s.usb || [];
  $("usbPerm").classList.toggle("hidden", !usb.some(u => !u.permission));
  $("devDot").className = "dot" + (d ? " ok" : "");
  if (d) {
    $("devTitle").textContent = d.NAME || d.PRODUCT || "Apple 设备";
    $("devSub").textContent = "模式：" + (d.MODE || "?");
    $("devKv").innerHTML = ["PRODUCT","MODEL","CPID","ECID","MODE"].filter(k => d[k])
      .map(k => `<dt>${k}</dt><dd>${esc(d[k])}</dd>`).join("");
    $("devKv").classList.remove("hidden");
    $("howto").open = false;
  } else if (s.restore.status === "running") {
    $("devTitle").textContent = "正在恢复…";
    $("devSub").textContent = usb.length
      ? "Mac 已连接，正在切换模式。"
      : "Mac 已暂时断开，等待它重新连接（最多 3 分钟），期间请勿拔线。";
  } else if (s.restore.status === "done") {
    $("devTitle").textContent = s.restore.dry_run ? "测试完成" : "恢复完成";
    $("devSub").textContent = s.restore.dry_run
      ? "未向 Mac 发送任何内容。"
      : "Mac 会自动重启；看到 Apple 标志后即可拔掉数据线。";
  } else if (s.restore.status === "error") {
    $("devTitle").textContent = s.restore.dry_run ? "测试失败" : "恢复失败";
    $("devSub").textContent = "Mac 通常会自动回到 DFU/恢复模式，可直接重试。";
  } else {
    $("devTitle").textContent = "没有处于 DFU 模式的 Mac";
    $("devSub").textContent = usb.some(u => !u.permission) ? "已连接 Apple 设备，需要授权。"
      : usb.length ? "已连接 Apple 设备，但未处于 DFU 模式。" : "请按照下方步骤操作。";
    $("devKv").classList.add("hidden");
  }
  const id = d && d.PRODUCT;
  if (id && id !== loadedFwFor) { loadedFwFor = id; loadFirmwares(id); }
}

async function loadFirmwares(id) {
  $("fwStatus").textContent = "正在查找适用于 " + id + " 的固件…";
  $("fwList").innerHTML = "";
  try {
    const j = await api("/api/firmwares?id=" + encodeURIComponent(id));
    if (j.pending) {
      // 查询在后台线程进行，避免阻塞页面；稍后再取一次结果
      setTimeout(() => {
        if (lastState && lastState.device && lastState.device.PRODUCT === id) loadFirmwares(id);
        else loadedFwFor = null;
      }, 2500);
      return;
    }
    if (j.error) throw new Error(j.error);
    const signed = j.firmwares.filter(f => f.signed);
    $("fwStatus").textContent = signed.length
      ? `${j.name || id}。推荐使用最新版本。`
      : "Apple 目前没有为此机型签名任何版本。";
    $("fwList").innerHTML = signed.map((f, i) => `
      <div class="item${i >= 3 ? " more hidden" : ""}">
        <div class="grow"><div class="title">macOS ${esc(f.version)} ${i === 0 ? '<span class="badge">推荐</span>' : ""}</div>
          <div class="muted">${esc(f.buildid)} · ${fmt(f.filesize)}</div></div>
        <button class="small" data-i="${i}">下载</button>
      </div>`).join("") + (signed.length > 3
      ? `<div class="item"><button class="small secondary" id="fwMore">显示其余 ${signed.length - 3} 个旧版本</button></div>` : "");
    if ($("fwMore")) $("fwMore").onclick = e => {
      $("fwList").querySelectorAll(".more").forEach(el => el.classList.remove("hidden"));
      e.target.parentElement.remove();
    };
    $("fwList").querySelectorAll("button[data-i]").forEach(b => b.onclick = async () => {
      const f = signed[+b.dataset.i];
      b.disabled = true;
      try { await api("/api/download", { url: f.url, sha1: f.sha1sum, size: f.filesize }); }
      catch (e) { alert(e.message); }
      b.disabled = false;
    });
  } catch (e) {
    $("fwStatus").textContent = "无法访问 ipsw.me：" + e.message + "。请检查网络连接。";
    // 保留 loadedFwFor，避免每秒重画一次；与后端 15 s 错误缓存对齐后自动重试
    setTimeout(() => {
      if (lastState && lastState.device && lastState.device.PRODUCT === id) loadFirmwares(id);
      else loadedFwFor = null;
    }, 15000);
  }
}

function renderDownload(dl) {
  $("dlBox").classList.toggle("hidden", !dl);
  if (!dl) return;
  const pct = dl.total ? dl.done / dl.total : 0;
  $("dlName").textContent = dl.file;
  $("dlBar").style.width = (pct * 100).toFixed(1) + "%";
  const labels = {
    running: `${fmt(dl.done)} / ${fmt(dl.total)} · ${fmt(dl.speed)}/s`,
    checking: "正在核对已下载部分，以便断点续传…",
    done: "下载完成并已校验 ✓",
    copying: `正在导入：${fmt(dl.done)}${dl.total ? " / " + fmt(dl.total) : ""} · ${fmt(dl.speed)}/s`,
    imported: "导入完成 ✓ 现在可以在“恢复”中选用它。",
    cancelled: "已暂停（重新点下载可从断点继续）", cancelled_import: "已取消导入（需要重新选择文件）", error: "错误" };
  $("dlText").textContent = labels[dl.status] || dl.status;
  $("dlCancel").classList.toggle("hidden", !["running","checking","copying"].includes(dl.status));
  $("dlErr").textContent = dl.error || "";
}

async function loadLocal() {
  try {
    const j = await api("/api/ipsws");
    $("localList").innerHTML = j.files.length ? j.files.map(f => `
      <div class="item"><div class="grow"><div class="title" style="word-break:break-all">${esc(f.file)}</div>
        <div class="muted">${fmt(f.size)}</div></div>
        <button class="small secondary" data-f="${esc(f.file)}">删除</button></div>`).join("")
      : `<div class="muted">尚未下载任何固件。</div>`;
    $("localList").querySelectorAll("button").forEach(b => b.onclick = async () => {
      if (!confirm("从本机删除 " + b.dataset.f + "？")) return;
      try { await api("/api/ipsws/delete", { file: b.dataset.f }); loadLocal(); } catch (e) { alert(e.message); }
    });
    $("diskFree").textContent = `本机可用空间：${fmt(j.free)}`;
    const cur = $("ipswSel").value;
    $("ipswSel").innerHTML = j.files.length
      ? j.files.map(f => `<option${f.file === cur ? " selected" : ""}>${esc(f.file)}</option>`).join("")
      : `<option value="">请先下载固件</option>`;
  } catch (e) { $("localList").textContent = e.message; }
}

function renderRestore(s) {
  const r = s.restore, running = r.status === "running";
  $("restoreBtn").disabled = running || !s.device || !$("ipswSel").value;
  $("testBtn").disabled = $("restoreBtn").disabled;
  $("restoreBtn").textContent = running && !r.dry_run ? "正在恢复…" : "开始";
  $("testBtn").textContent = running && r.dry_run ? "正在测试…" : "仅测试（不做任何更改）";
  $("progBox").classList.toggle("hidden", r.status === "idle");
  $("progStep").textContent = r.step || "";
  $("progStep").style.color = r.status === "error" ? "var(--bad)" : r.status === "done" ? "var(--ok)" : "";
  const indet = running && r.progress == null;
  $("progBarWrap").className = "bar" + (indet ? " indet" : "");
  $("progBar").style.width = indet ? "" : ((r.progress ?? (r.status === "done" ? 1 : 0)) * 100).toFixed(1) + "%";
  const mins = r.started ? Math.floor((Date.now() / 1000 - r.started) / 60) : 0;
  $("progText").textContent = r.dry_run
    ? (running ? `测试中 · ${mins} 分钟 · 通常需要 1–3 分钟`
       : r.status === "done" ? "未向 Mac 发送任何内容。现在可以点按“开始”。"
       : r.status === "error" ? "未向 Mac 发送任何内容。恢复前请先查看日志。" : "")
    : running ? `${r.erase ? "正在抹掉并恢复" : "正在恢复（保留数据）"} · ${mins} 分钟 · 通常需要 15–40 分钟`
    : r.status === "done" ? "Mac 会自动重启。看到 Apple 标志后即可拔掉数据线。"
    : r.status === "error" ? "请直接重试（IPSW 已保留，不会重新下载）；若“恢复（保留数据）”反复失败，请改用“抹掉并恢复”。" : "";
  $("warnText").classList.toggle("hidden", !running || r.dry_run);
}

async function poll() {
  try {
    const s = await api("/api/state?since=" + logNext);
    if (s.log_next < logNext) logText = "";  // 日志已被清空
    if (s.log.length) {
      logText = (logText + s.log.join("\n") + "\n").slice(-60000);
      const pre = $("log"), atBottom = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 20;
      pre.textContent = logText;
      if (atBottom) pre.scrollTop = pre.scrollHeight;
    }
    logNext = s.log_next;
    if (s.version) $("ver").textContent = "v" + s.version;
    const prevDl = lastState && lastState.download && lastState.download.status;
    renderDevice(s); renderDownload(s.download); renderRestore(s);
    if (s.download && s.download.status !== prevDl) loadLocal();
    lastState = s;
  } catch (e) {
    $("devTitle").textContent = "内部错误";
    $("devSub").textContent = e.message;
    $("devDot").className = "dot";
  }
  setTimeout(poll, 1000);
}

$("restoreBtn").onclick = async () => {
  const erase = document.querySelector("input[name=mode]:checked").value === "erase";
  const file = $("ipswSel").value;
  const msg = erase
    ? "这将抹掉 Mac 的整个磁盘。\n\n使用 " + file + " 抹掉并恢复？"
    : "使用 " + file + " 恢复（保留数据）？你的数据会保留。";
  if (!confirm(msg)) return;
  $("restoreErr").textContent = "";
  try { await api("/api/restore", { file, erase }); } catch (e) { $("restoreErr").textContent = e.message; }
};
$("testBtn").onclick = async () => {
  const erase = document.querySelector("input[name=mode]:checked").value === "erase";
  $("restoreErr").textContent = "";
  try { await api("/api/restore", { file: $("ipswSel").value, erase, dry_run: true }); }
  catch (e) { $("restoreErr").textContent = e.message; }
};
$("importBtn").onclick = () => DFU.pickIpsw();
$("usbPermBtn").onclick = () => api("/api/usb/request", {}).catch(e => alert(e.message));
$("dlCancel").onclick = () => api("/api/download/cancel", {}).catch(e => alert(e.message));
$("logShare").onclick = () => DFU.shareText(logText || "（空）");
$("logClear").onclick = () => api("/api/log/clear", {}).then(() => { logText = ""; $("log").textContent = "（空）"; });
$("ipswSel").onchange = () => lastState && renderRestore(lastState);

loadLocal();
poll();
