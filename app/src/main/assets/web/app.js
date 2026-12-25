(() => {
  "use strict";

  const LARGE_MESSAGE_BYTES = 64 * 1024;
  const MAX_RECONNECT_MS = 15000;
  const MAX_BATCH_FILES = 250;
  const LAN_PROBE_TIMEOUT_MS = 2500;

  // Parse Smart Invite Link parameters (?lan=...&wan=... or #lan=...&wan=...)
  const inviteParams = new URLSearchParams(location.search || location.hash.replace(/^#/, ""));
  const inviteLan = inviteParams.get("lan");
  const inviteWan = inviteParams.get("wan");
  if (inviteLan) localStorage.setItem("wifichat_lan_url", inviteLan.replace(/\/+$/, ""));
  if (inviteWan) localStorage.setItem("wifichat_tunnel_url", inviteWan.replace(/\/+$/, ""));

  let apiBase = location.origin;
  let activeChannel = location.protocol === "https:" ? "Internet Tunnel" : "LAN";
  let lanUrlCached = localStorage.getItem("wifichat_lan_url") || "";
  let tunnelUrl = localStorage.getItem("wifichat_tunnel_url") || "";

  let sessionToken = localStorage.getItem("wifichat_token") || null;
  let clientId = null;
  let clientLabel = "Web Client";
  let codeMode = false;
  let editingMessageId = null;

  let ws = null;
  let reconnectAttempts = 0;
  let reconnectTimer = null;
  let pingTimer = null;
  let pairingPollTimer = null;
  let activeUploadXhr = null;

  const messagesMap = new Map();
  const expandedFolders = new Set();
  let openMenuId = null;

  // DOM Elements
  const loginView = document.getElementById("login-view");
  const pairingView = document.getElementById("pairing-view");
  const chatView = document.getElementById("chat-view");

  const loginForm = document.getElementById("login-form");
  const loginPassword = document.getElementById("login-password");
  const loginLabel = document.getElementById("login-label");
  const loginError = document.getElementById("login-error");
  const loginChannelBadge = document.getElementById("login-channel-badge");
  const tunnelUrlInput = document.getElementById("tunnel-url-input");
  const saveTunnelBtn = document.getElementById("save-tunnel-btn");

  const pairingChannelBadge = document.getElementById("pairing-channel-badge");
  const pairingSasCode = document.getElementById("pairing-sas-code");
  const pairingDeviceInfo = document.getElementById("pairing-device-info");
  const cancelPairingBtn = document.getElementById("cancel-pairing-btn");

  const wsIndicator = document.getElementById("ws-indicator");
  const channelBadge = document.getElementById("channel-badge");
  const onlineCount = document.getElementById("online-count");
  const clientIdentity = document.getElementById("client-identity");
  const themeToggle = document.getElementById("theme-toggle");
  const themeIcon = document.getElementById("theme-icon");
  const logoutBtn = document.getElementById("logout-btn");

  const messagesContainer = document.getElementById("messages-container");
  const uploadProgressWrap = document.getElementById("upload-progress-wrap");
  const uploadFileName = document.getElementById("upload-file-name");
  const uploadPercent = document.getElementById("upload-percent");
  const uploadBarFill = document.getElementById("upload-bar-fill");
  const uploadCancelBtn = document.getElementById("upload-cancel-btn");

  const editBanner = document.getElementById("edit-banner");
  const cancelEditBtn = document.getElementById("cancel-edit-btn");

  const codeModeBtn = document.getElementById("code-mode-btn");
  const fileInput = document.getElementById("file-input");
  const folderTriggerBtn = document.getElementById("folder-trigger-btn");
  const folderInput = document.getElementById("folder-input");
  const transportHint = document.getElementById("transport-hint");
  const messageInput = document.getElementById("message-input");
  const sendBtn = document.getElementById("send-btn");
  const toastEl = document.getElementById("toast");

  tunnelUrlInput.value = tunnelUrl;

  saveTunnelBtn.addEventListener("click", () => {
    const cleaned = tunnelUrlInput.value.trim().replace(/\/+$/, "");
    if (cleaned && !cleaned.startsWith("https://") && !cleaned.startsWith("http://")) {
      showToast("آدرس تونل باید با https:// یا http:// شروع شود");
      return;
    }
    tunnelUrl = cleaned;
    localStorage.setItem("wifichat_tunnel_url", tunnelUrl);
    showToast(tunnelUrl ? "آدرس تونل ذخیره شد" : "آدرس تونل پاک شد");
  });

  // Theme setup (Dark Mode default)
  const savedTheme = localStorage.getItem("wifichat_theme") || "dark";
  applyTheme(savedTheme);

  function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    themeIcon.textContent = theme === "dark" ? "☀️" : "🌙";
    localStorage.setItem("wifichat_theme", theme);
  }

  themeToggle.addEventListener("click", () => {
    const current = document.documentElement.getAttribute("data-theme");
    applyTheme(current === "dark" ? "light" : "dark");
  });

  function updateChannelBadges(channel) {
    activeChannel = channel;
    const isTunnel = channel === "Internet Tunnel";
    const cls = isTunnel ? "channel-badge tunnel" : "channel-badge lan";
    const text = isTunnel ? "Internet Tunnel" : "LAN";
    [loginChannelBadge, pairingChannelBadge, channelBadge].forEach((el) => {
      if (el) {
        el.className = cls;
        el.textContent = text;
      }
    });
  }

  function showToast(text) {
    toastEl.textContent = text;
    toastEl.classList.remove("hidden");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => toastEl.classList.add("hidden"), 2800);
  }

  function authHeaders(extra = {}) {
    const headers = { ...extra };
    if (sessionToken) {
      headers["Authorization"] = `Bearer ${sessionToken}`;
    }
    return headers;
  }

  function apiUrl(path) {
    return `${apiBase}${path}`;
  }

  function showLogin(errorMsg = "") {
    stopPairingPoll();
    disconnectWs();
    pairingView.classList.add("hidden");
    chatView.classList.add("hidden");
    loginView.classList.remove("hidden");
    if (errorMsg) {
      loginError.textContent = errorMsg;
      loginError.classList.remove("hidden");
    } else {
      loginError.classList.add("hidden");
    }
  }

  function showPairing(sasCode, label, channel) {
    loginView.classList.add("hidden");
    chatView.classList.add("hidden");
    pairingView.classList.remove("hidden");
    pairingSasCode.textContent = sasCode;
    pairingDeviceInfo.textContent = `${label} • ${channel}`;
    updateChannelBadges(channel);
  }

  function showChat() {
    stopPairingPoll();
    loginView.classList.add("hidden");
    pairingView.classList.add("hidden");
    chatView.classList.remove("hidden");
    clientIdentity.textContent = clientLabel ? `${clientLabel} (${clientId || ""})` : "";
    updateChannelBadges(activeChannel);
  }

  function stopPairingPoll() {
    clearInterval(pairingPollTimer);
    pairingPollTimer = null;
  }

  cancelPairingBtn.addEventListener("click", () => {
    stopPairingPoll();
    showLogin();
  });

  // Smart LAN-First Probe (2.5s timeout) + Automatic Tunnel Fallback
  async function probeEndpoint(baseUrl, timeoutMs) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const res = await fetch(`${baseUrl}/api/health`, {
        signal: controller.signal,
        cache: "no-store"
      });
      return res.ok;
    } catch {
      return false;
    } finally {
      clearTimeout(timer);
    }
  }

  async function selectBestEndpoint() {
    const originOk = await probeEndpoint(location.origin, LAN_PROBE_TIMEOUT_MS);
    if (originOk) {
      apiBase = location.origin;
      const detected = location.protocol === "https:" ? "Internet Tunnel" : "LAN";
      updateChannelBadges(detected);
      // Sync host-configured tunnel URL quietly for future fallback
      try {
        const cfgRes = await fetch(apiUrl("/api/config/network"), { cache: "no-store" });
        if (cfgRes.ok) {
          const cfg = await cfgRes.json();
          if (cfg.tunnelUrl && !tunnelUrl) {
            tunnelUrl = cfg.tunnelUrl;
            tunnelUrlInput.value = tunnelUrl;
            localStorage.setItem("wifichat_tunnel_url", tunnelUrl);
          }
        }
      } catch {
        // Ignore config sync errors
      }
      return true;
    }

    if (tunnelUrl) {
      const tunnelOk = await probeEndpoint(tunnelUrl, 5000);
      if (tunnelOk) {
        apiBase = tunnelUrl;
        updateChannelBadges("Internet Tunnel");
        showToast("شبکه LAN در دسترس نبود؛ اتصال از طریق Internet Tunnel برقرار شد.");
        return true;
      }
    }

    apiBase = location.origin;
    updateChannelBadges("LAN");
    return false;
  }

  async function bootstrap() {
    await selectBestEndpoint();
    try {
      const res = await fetch(apiUrl("/api/auth/me"), {
        credentials: "same-origin",
        headers: authHeaders()
      });
      if (!res.ok) {
        sessionToken = null;
        localStorage.removeItem("wifichat_token");
        showLogin();
        return;
      }
      const data = await res.json();
      clientId = data.clientId;
      clientLabel = data.clientLabel || "Web Client";
      if (data.channel) updateChannelBadges(data.channel);
      showChat();
      await loadMessages();
      connectWs();
    } catch {
      showLogin("خطا در اتصال به سرور");
    }
  }

  loginForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    loginError.classList.add("hidden");

    const password = loginPassword.value;
    const label = loginLabel.value.trim() || "Web Client";

    await selectBestEndpoint();

    try {
      const res = await fetch(apiUrl("/api/auth/login"), {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ password, label, channel: activeChannel })
      });

      const data = await res.json().catch(() => ({}));
      if (res.status === 202 && data.pairingId) {
        loginPassword.value = "";
        showPairing(data.sasCode || "------", data.clientLabel || label, data.channel || activeChannel);
        startPairingPoll(data.pairingId);
        return;
      }

      if (!res.ok) {
        loginError.textContent = data.error || "رمز عبور اشتباه است";
        loginError.classList.remove("hidden");
        return;
      }
    } catch {
      loginError.textContent = "عدم دسترسی به سرور (LAN و تونل در دسترس نیستند)";
      loginError.classList.remove("hidden");
    }
  });

  function startPairingPoll(pairingId) {
    stopPairingPoll();
    pairingPollTimer = setInterval(async () => {
      try {
        const res = await fetch(apiUrl(`/api/auth/pairing/${encodeURIComponent(pairingId)}`), {
          credentials: "same-origin",
          cache: "no-store"
        });
        const data = await res.json().catch(() => ({}));
        if (data.status === "approved" && data.token) {
          stopPairingPoll();
          sessionToken = data.token;
          localStorage.setItem("wifichat_token", sessionToken);
          clientId = data.clientId;
          clientLabel = data.clientLabel || "Web Client";
          if (data.channel) updateChannelBadges(data.channel);
          showChat();
          await loadMessages();
          connectWs();
        } else if (data.status === "rejected" || res.status === 403) {
          stopPairingPoll();
          showLogin("درخواست اتصال توسط میزبان رد شد.");
        } else if (data.status === "expired" || res.status === 404 || res.status === 410) {
          stopPairingPoll();
          showLogin("زمان تأیید به پایان رسید. دوباره تلاش کنید.");
        }
      } catch {
        // Retry next tick
      }
    }, 1500);
  }

  logoutBtn.addEventListener("click", async () => {
    try {
      await fetch(apiUrl("/api/auth/logout"), {
        method: "POST",
        credentials: "same-origin",
        headers: authHeaders()
      });
    } catch {
      // Ignore network errors
    }
    sessionToken = null;
    localStorage.removeItem("wifichat_token");
    messagesMap.clear();
    renderMessages();
    showLogin();
  });

  async function loadMessages() {
    const res = await fetch(apiUrl("/api/messages"), {
      credentials: "same-origin",
      headers: authHeaders()
    });
    if (res.status === 401) {
      showLogin("نشست منقضی شده است. دوباره وارد شوید.");
      return;
    }
    if (!res.ok) return;
    const list = await res.json();
    messagesMap.clear();
    list.forEach((m) => messagesMap.set(m.id, m));
    renderMessages(true);
  }

  function buildWsUrl() {
    const url = new URL(apiBase);
    const proto = url.protocol === "https:" ? "wss:" : "ws:";
    const tokenQuery = sessionToken ? `?token=${encodeURIComponent(sessionToken)}` : "";
    return `${proto}//${url.host}/ws${tokenQuery}`;
  }

  function connectWs() {
    disconnectWs();
    ws = new WebSocket(buildWsUrl());

    ws.onopen = () => {
      reconnectAttempts = 0;
      wsIndicator.classList.remove("offline");
      wsIndicator.classList.add("online");
      clearInterval(pingTimer);
      pingTimer = setInterval(() => {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ action: "ping" }));
        }
      }, 20000);
    };

    ws.onmessage = (event) => {
      let data;
      try {
        data = JSON.parse(event.data);
      } catch {
        return;
      }

      if (data.clientsCount != null) {
        onlineCount.textContent = `${data.clientsCount} online`;
      }

      switch (data.event) {
        case "connected":
          if (data.clientId) clientId = data.clientId;
          break;
        case "message_created":
        case "message_updated":
          if (data.message && data.message.id) {
            messagesMap.set(data.message.id, data.message);
            renderMessages(data.event === "message_created");
          }
          break;
        case "message_deleted":
          if (data.messageId) {
            messagesMap.delete(data.messageId);
            renderMessages(false);
          }
          break;
        case "session_revoked":
          if (!data.clientId || data.clientId === clientId) {
            sessionToken = null;
            localStorage.removeItem("wifichat_token");
            showLogin("دسترسی این دستگاه توسط میزبان لغو شد.");
          }
          break;
      }
    };

    ws.onclose = () => {
      wsIndicator.classList.remove("online");
      wsIndicator.classList.add("offline");
      clearInterval(pingTimer);
      if (sessionToken) {
        const delay = Math.min(1000 * Math.pow(2, reconnectAttempts), MAX_RECONNECT_MS);
        reconnectAttempts++;
        reconnectTimer = setTimeout(async () => {
          await selectBestEndpoint();
          connectWs();
        }, delay);
      }
    };

    ws.onerror = () => {
      if (ws) ws.close();
    };
  }

  function disconnectWs() {
    clearTimeout(reconnectTimer);
    clearInterval(pingTimer);
    if (ws) {
      ws.onclose = null;
      ws.close();
      ws = null;
    }
    wsIndicator.classList.remove("online");
    wsIndicator.classList.add("offline");
  }

  // Composer helpers
  codeModeBtn.addEventListener("click", () => {
    codeMode = !codeMode;
    codeModeBtn.classList.toggle("active", codeMode);
    codeModeBtn.setAttribute("aria-pressed", String(codeMode));
    messageInput.classList.toggle("code-mode", codeMode);
    messageInput.dir = codeMode ? "ltr" : "auto";
    messageInput.focus();
  });

  messageInput.addEventListener("input", () => {
    const byteLen = new TextEncoder().encode(messageInput.value).length;
    transportHint.textContent = byteLen > LARGE_MESSAGE_BYTES ? "HTTP (Large)" : "WS";
  });

  cancelEditBtn.addEventListener("click", () => {
    editingMessageId = null;
    editBanner.classList.add("hidden");
    messageInput.value = "";
    sendBtn.textContent = "ارسال";
  });

  sendBtn.addEventListener("click", handleSend);

  messageInput.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && !e.shiftKey && !codeMode) {
      e.preventDefault();
      handleSend();
    } else if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      handleSend();
    }
  });

  async function handleSend() {
    const content = messageInput.value;
    if (!content) return;
    const type = codeMode ? "code" : "text";

    if (editingMessageId) {
      const targetId = editingMessageId;
      try {
        const res = await fetch(apiUrl(`/api/messages/${encodeURIComponent(targetId)}`), {
          method: "PUT",
          credentials: "same-origin",
          headers: authHeaders({ "Content-Type": "application/json" }),
          body: JSON.stringify({ content, type })
        });
        if (res.status === 401) return showLogin("نشست منقضی شده است.");
        if (!res.ok) {
          showToast("خطا در ویرایش پیام");
          return;
        }
        editingMessageId = null;
        editBanner.classList.add("hidden");
        sendBtn.textContent = "ارسال";
        messageInput.value = "";
      } catch {
        showToast("خطای شبکه در ویرایش");
      }
      return;
    }

    const byteLen = new TextEncoder().encode(content).length;
    if (byteLen > LARGE_MESSAGE_BYTES || !ws || ws.readyState !== WebSocket.OPEN) {
      try {
        const res = await fetch(apiUrl("/api/messages"), {
          method: "POST",
          credentials: "same-origin",
          headers: authHeaders({ "Content-Type": "application/json" }),
          body: JSON.stringify({ type, content, senderLabel: clientLabel })
        });
        if (res.status === 401) return showLogin("نشست منقضی شده است.");
        if (!res.ok) {
          showToast("خطا در ارسال پیام");
          return;
        }
        messageInput.value = "";
        transportHint.textContent = "WS";
      } catch {
        showToast("خطای شبکه در ارسال");
      }
      return;
    }

    ws.send(
      JSON.stringify({
        action: "send_message",
        type,
        content,
        senderLabel: clientLabel
      })
    );
    messageInput.value = "";
  }

  uploadCancelBtn.addEventListener("click", () => {
    if (activeUploadXhr) {
      activeUploadXhr.abort();
      activeUploadXhr = null;
      uploadProgressWrap.classList.add("hidden");
      showToast("آپلود لغو شد");
    }
  });

  fileInput.addEventListener("change", () => {
    const files = Array.from(fileInput.files || []);
    fileInput.value = "";
    if (files.length === 0) return;

    if (files.length === 1) {
      uploadSingleFile(files[0]);
    } else {
      uploadBatchOrFolder(files, true);
    }
  });

  const supportsDirectoryPicker = "webkitdirectory" in document.createElement("input");
  folderTriggerBtn.addEventListener("click", () => {
    if (!supportsDirectoryPicker) {
      showToast("این مرورگر از انتخاب مستقیم پوشه پشتیبانی نمی‌کند؛ از «انتخاب چند فایل» استفاده کنید.");
      return;
    }
    folderInput.click();
  });

  folderInput.addEventListener("change", () => {
    const files = Array.from(folderInput.files || []);
    folderInput.value = "";
    if (files.length === 0) return;
    uploadBatchOrFolder(files, false);
  });

  function uploadSingleFile(file) {
    if (activeUploadXhr) {
      showToast("یک آپلود دیگر در حال انجام است");
      return;
    }
    const formData = new FormData();
    formData.append("senderLabel", clientLabel);
    formData.append("file", file, file.name);

    sendUploadXhr(apiUrl("/api/files/upload"), formData, file.name, `فایل ارسال شد: ${file.name}`);
  }

  function uploadBatchOrFolder(files, isBatch) {
    if (activeUploadXhr) {
      showToast("یک آپلود دیگر در حال انجام است");
      return;
    }
    if (files.length > MAX_BATCH_FILES) {
      showToast(`حداکثر ${MAX_BATCH_FILES} فایل در هر ارسال مجاز است.`);
      return;
    }

    const totalBytes = files.reduce((sum, f) => sum + (f.size || 0), 0);
    const relativePaths = files.map((f) =>
      isBatch ? f.name : (f.webkitRelativePath || f.name)
    );
    const folderName = isBatch
      ? `Selected Files (${files.length})`
      : (relativePaths[0].split("/")[0] || "Folder");

    const formData = new FormData();
    formData.append("senderLabel", clientLabel);
    formData.append("folderName", folderName);
    formData.append("isBatch", String(isBatch));
    formData.append("relativePaths", JSON.stringify(relativePaths));

    files.forEach((file) => {
      formData.append("file", file, file.name);
    });

    const label = `${isBatch ? "چند فایل" : "پوشه"}: ${folderName} (${files.length} فایل • ${formatBytes(totalBytes)})`;
    sendUploadXhr(
      apiUrl("/api/files/upload-batch"),
      formData,
      label,
      `${isBatch ? "فایل‌ها ارسال شدند" : "پوشه ارسال شد"}: ${folderName} (${files.length} فایل)`
    );
  }

  function sendUploadXhr(url, formData, progressLabel, successMsg) {
    const xhr = new XMLHttpRequest();
    activeUploadXhr = xhr;
    xhr.open("POST", url, true);
    xhr.withCredentials = true;
    if (sessionToken) {
      xhr.setRequestHeader("Authorization", `Bearer ${sessionToken}`);
    }

    uploadProgressWrap.classList.remove("hidden");
    uploadFileName.textContent = progressLabel;
    uploadPercent.textContent = "0%";
    uploadBarFill.style.width = "0%";

    xhr.upload.onprogress = (ev) => {
      if (ev.lengthComputable) {
        const pct = Math.round((ev.loaded / ev.total) * 100);
        uploadPercent.textContent = `${pct}%`;
        uploadBarFill.style.width = `${pct}%`;
      }
    };

    xhr.onload = () => {
      activeUploadXhr = null;
      uploadProgressWrap.classList.add("hidden");
      if (xhr.status === 401) {
        showLogin("نشست منقضی شده است.");
        return;
      }
      if (xhr.status >= 200 && xhr.status < 300) {
        showToast(successMsg);
      } else {
        let errText = "خطا در آپلود";
        try {
          const parsed = JSON.parse(xhr.responseText);
          if (parsed && parsed.error) errText = parsed.error;
        } catch {
          // keep default
        }
        showToast(errText);
      }
    };

    xhr.onerror = () => {
      activeUploadXhr = null;
      uploadProgressWrap.classList.add("hidden");
      showToast("خطای شبکه در آپلود");
    };

    xhr.onabort = () => {
      activeUploadXhr = null;
      uploadProgressWrap.classList.add("hidden");
    };

    xhr.send(formData);
  }

  async function copyFullText(rawText) {
    try {
      if (navigator.clipboard && window.isSecureContext) {
        await navigator.clipboard.writeText(rawText);
        showToast("متن کامل کپی شد");
        return;
      }
    } catch {
      // Fallback below
    }
    const ta = document.createElement("textarea");
    ta.value = rawText;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.left = "-9999px";
    document.body.appendChild(ta);
    ta.select();
    try {
      document.execCommand("copy");
      showToast("متن کامل کپی شد");
    } catch {
      showToast("کپی ناموفق بود");
    }
    document.body.removeChild(ta);
  }

  function formatTime(epoch) {
    return new Date(epoch).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  }

  function formatBytes(bytes) {
    if (!bytes || bytes < 1024) return `${bytes || 0} B`;
    const kb = bytes / 1024;
    if (kb < 1024) return `${kb.toFixed(1)} KB`;
    return `${(kb / 1024).toFixed(2)} MB`;
  }

  function hasRtlChar(str) {
    return /[\u0600-\u06FF\u0750-\u077F\u08A0-\u08FF\uFB50-\uFDFF\uFE70-\uFEFF]/.test(str);
  }

  document.addEventListener("click", (e) => {
    if (!e.target.closest(".menu-wrap")) {
      openMenuId = null;
      document.querySelectorAll(".dropdown-menu").forEach((el) => el.classList.add("hidden"));
    }
  });

  function renderMessages(scrollToBottom = false) {
    const sorted = Array.from(messagesMap.values()).sort((a, b) => a.timestamp - b.timestamp);
    messagesContainer.innerHTML = "";

    if (sorted.length === 0) {
      const empty = document.createElement("div");
      empty.className = "empty-state";
      empty.textContent = "هنوز پیامی ثبت نشده است. اولین پیام، فایل یا پوشه را ارسال کنید.";
      messagesContainer.appendChild(empty);
      return;
    }

    for (const msg of sorted) {
      const isOutgoing = msg.senderId === clientId;
      const isFileOrFolder = msg.type === "file" || msg.type === "folder";

      const row = document.createElement("div");
      row.className = `msg-row ${isOutgoing ? "outgoing" : "incoming"}`;

      const bubble = document.createElement("div");
      bubble.className = `msg-bubble ${isFileOrFolder ? "file-bubble" : ""}`;

      const header = document.createElement("div");
      header.className = "msg-header";

      const sender = document.createElement("span");
      sender.className = "sender-label";
      sender.textContent = msg.senderLabel || (isOutgoing ? "You" : "Peer");
      header.appendChild(sender);

      const menuWrap = document.createElement("div");
      menuWrap.className = "menu-wrap";

      const trigger = document.createElement("button");
      trigger.type = "button";
      trigger.className = "menu-trigger";
      trigger.textContent = "⋮";
      trigger.title = "گزینه‌ها";

      const dropdown = document.createElement("div");
      dropdown.className = `dropdown-menu ${openMenuId === msg.id ? "" : "hidden"}`;

      const addMenuItem = (label, onClick, isDanger = false) => {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.textContent = label;
        if (isDanger) btn.className = "danger";
        btn.addEventListener("click", () => {
          openMenuId = null;
          dropdown.classList.add("hidden");
          onClick();
        });
        dropdown.appendChild(btn);
      };

      addMenuItem("کپی (Copy)", () => copyFullText(msg.content));
      if (!isFileOrFolder) {
        addMenuItem("ویرایش (Edit)", () => {
          editingMessageId = msg.id;
          messageInput.value = msg.content;
          codeMode = msg.type === "code";
          codeModeBtn.classList.toggle("active", codeMode);
          messageInput.classList.toggle("code-mode", codeMode);
          messageInput.dir = codeMode ? "ltr" : "auto";
          editBanner.classList.remove("hidden");
          sendBtn.textContent = "ذخیره";
          messageInput.focus();
        });
        addMenuItem("پیست (Paste)", () => {
          messageInput.value = messageInput.value
            ? `${messageInput.value}\n${msg.content}`
            : msg.content;
          messageInput.focus();
        });
      }
      addMenuItem(
        "حذف (Delete)",
        async () => {
          const res = await fetch(apiUrl(`/api/messages/${encodeURIComponent(msg.id)}`), {
            method: "DELETE",
            credentials: "same-origin",
            headers: authHeaders()
          });
          if (res.status === 401) showLogin("نشست منقضی شده است.");
          else if (!res.ok) showToast("خطا در حذف پیام");
        },
        true
      );

      trigger.addEventListener("click", (e) => {
        e.stopPropagation();
        const shouldOpen = dropdown.classList.contains("hidden");
        document.querySelectorAll(".dropdown-menu").forEach((el) => el.classList.add("hidden"));
        openMenuId = shouldOpen ? msg.id : null;
        dropdown.classList.toggle("hidden", !shouldOpen);
      });

      menuWrap.appendChild(trigger);
      menuWrap.appendChild(dropdown);
      header.appendChild(menuWrap);
      bubble.appendChild(header);

      if (msg.type === "code") {
        const wrap = document.createElement("div");
        wrap.className = "code-block-wrap";

        const toolbar = document.createElement("div");
        toolbar.className = "code-toolbar";
        const tag = document.createElement("span");
        tag.textContent = "CODE (LTR)";
        const copyBtn = document.createElement("button");
        copyBtn.type = "button";
        copyBtn.className = "code-copy-btn";
        copyBtn.textContent = "Copy Code";
        copyBtn.addEventListener("click", () => copyFullText(msg.content));
        toolbar.appendChild(tag);
        toolbar.appendChild(copyBtn);

        const pre = document.createElement("pre");
        const code = document.createElement("code");
        code.textContent = msg.content;
        pre.appendChild(code);

        wrap.appendChild(toolbar);
        wrap.appendChild(pre);
        bubble.appendChild(wrap);
      } else if (msg.type === "file") {
        const card = document.createElement("div");
        card.className = "file-card";

        const iconBox = document.createElement("div");
        iconBox.className = "file-icon-box";
        iconBox.textContent = isOutgoing ? "⬆️" : "⬇️";

        const meta = document.createElement("div");
        meta.className = "file-meta";

        const fName = document.createElement("div");
        fName.className = "file-name";
        fName.textContent = msg.fileName || msg.content;

        const fSub = document.createElement("div");
        fSub.className = "file-sub";
        fSub.textContent = `${isOutgoing ? "آپلود شده (Uploaded)" : "دریافت شده (Received)"} • ${formatBytes(msg.fileSize)}`;

        meta.appendChild(fName);
        meta.appendChild(fSub);

        if (msg.fileId) {
          const dl = document.createElement("a");
          dl.className = "file-download-btn";
          dl.href = apiUrl(`/api/files/download/${encodeURIComponent(msg.fileId)}`);
          dl.setAttribute("download", msg.fileName || "file.bin");
          dl.textContent = "دانلود فایل";
          meta.appendChild(dl);
        }

        card.appendChild(iconBox);
        card.appendChild(meta);
        bubble.appendChild(card);
      } else if (msg.type === "folder") {
        let manifest = null;
        try {
          manifest = JSON.parse(msg.content);
        } catch {
          manifest = null;
        }

        if (!manifest) {
          const fallback = document.createElement("div");
          fallback.className = "file-name";
          fallback.textContent = msg.fileName || "Folder";
          bubble.appendChild(fallback);
        } else {
          const card = document.createElement("div");
          card.className = "file-card";

          const iconBox = document.createElement("div");
          iconBox.className = "file-icon-box";
          iconBox.textContent = manifest.isBatch ? "🗂️" : "📁";

          const meta = document.createElement("div");
          meta.className = "file-meta";

          const fName = document.createElement("div");
          fName.className = "file-name";
          fName.textContent = manifest.folderName || msg.fileName || "Folder";

          const fSub = document.createElement("div");
          fSub.className = "file-sub";
          const kind = manifest.isBatch ? "چند فایل" : "پوشه";
          fSub.textContent = `${kind} • ${manifest.totalFiles} فایل • ${formatBytes(manifest.totalSize)}`;

          meta.appendChild(fName);
          meta.appendChild(fSub);
          card.appendChild(iconBox);
          card.appendChild(meta);
          bubble.appendChild(card);

          const actions = document.createElement("div");
          actions.className = "folder-actions";

          const zipLink = document.createElement("a");
          zipLink.className = "file-download-btn";
          zipLink.href = apiUrl(`/api/folders/${encodeURIComponent(manifest.folderId)}/zip`);
          zipLink.setAttribute("download", `${manifest.folderName || "folder"}.zip`);
          zipLink.textContent = "دانلود همه (ZIP)";
          actions.appendChild(zipLink);

          const isExpanded = expandedFolders.has(msg.id);
          const toggleBtn = document.createElement("button");
          toggleBtn.type = "button";
          toggleBtn.className = "folder-toggle-btn";
          toggleBtn.textContent = isExpanded ? "بستن لیست" : `نمایش فایل‌ها (${manifest.totalFiles})`;
          toggleBtn.addEventListener("click", () => {
            if (expandedFolders.has(msg.id)) expandedFolders.delete(msg.id);
            else expandedFolders.add(msg.id);
            renderMessages(false);
          });
          actions.appendChild(toggleBtn);
          bubble.appendChild(actions);

          if (isExpanded && Array.isArray(manifest.files)) {
            const listEl = document.createElement("div");
            listEl.className = "folder-file-list";

            manifest.files.slice(0, 100).forEach((entry) => {
              const itemRow = document.createElement("div");
              itemRow.className = "folder-item-row";

              const pathEl = document.createElement("span");
              pathEl.className = "folder-item-path";
              pathEl.textContent = entry.relativePath || entry.fileName;
              pathEl.title = entry.relativePath || entry.fileName;

              const sizeEl = document.createElement("span");
              sizeEl.className = "folder-item-size";
              sizeEl.textContent = formatBytes(entry.size);

              const dlEl = document.createElement("a");
              dlEl.className = "folder-item-dl";
              dlEl.href = apiUrl(`/api/files/download/${encodeURIComponent(entry.fileId)}`);
              dlEl.setAttribute("download", entry.fileName || "file.bin");
              dlEl.textContent = "⬇️";
              dlEl.title = "دانلود این فایل";

              itemRow.appendChild(pathEl);
              itemRow.appendChild(sizeEl);
              itemRow.appendChild(dlEl);
              listEl.appendChild(itemRow);
            });

            if (manifest.files.length > 100) {
              const more = document.createElement("div");
              more.className = "file-sub";
              more.textContent = `... و ${manifest.files.length - 100} فایل دیگر (برای دریافت همه از دکمه ZIP استفاده کنید).`;
              listEl.appendChild(more);
            }

            bubble.appendChild(listEl);
          }
        }
      } else {
        const textDiv = document.createElement("div");
        textDiv.className = "msg-text";
        textDiv.dir = hasRtlChar(msg.content) ? "rtl" : "ltr";
        textDiv.textContent = msg.content;
        bubble.appendChild(textDiv);
      }

      const footer = document.createElement("div");
      footer.className = "msg-footer";
      if (msg.editedAt) {
        const ed = document.createElement("span");
        ed.textContent = "ویرایش‌شده •";
        footer.appendChild(ed);
      }
      const time = document.createElement("span");
      time.textContent = formatTime(msg.timestamp);
      footer.appendChild(time);
      bubble.appendChild(footer);

      row.appendChild(bubble);
      messagesContainer.appendChild(row);
    }

    if (scrollToBottom) {
      messagesContainer.scrollTop = messagesContainer.scrollHeight;
    }
  }

  bootstrap();
})();
