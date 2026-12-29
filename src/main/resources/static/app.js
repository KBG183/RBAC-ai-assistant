"use strict";

(() => {
  const state = {
    authHeader: null,
    currentUser: null,
    sessionGeneration: 0,
    activeStreamController: null,
    activeControllers: new Set()
  };

  const els = {
    accountPreset: document.getElementById("account-preset"),
    usernameInput: document.getElementById("username-input"),
    passwordInput: document.getElementById("password-input"),
    loginForm: document.getElementById("login-form"),
    logoutBtn: document.getElementById("logout-btn"),
    userBadge: document.getElementById("user-badge"),
    userSummary: document.getElementById("user-summary"),
    statusBanner: document.getElementById("status-banner"),
    workspace: document.getElementById("workspace"),
    chatForm: document.getElementById("chat-form"),
    chatInput: document.getElementById("chat-input"),
    chatSendBtn: document.getElementById("chat-send-btn"),
    chatCancelBtn: document.getElementById("chat-cancel-btn"),
    chatMessages: document.getElementById("chat-messages"),
    streamMeta: document.getElementById("stream-meta"),
    approvalFilter: document.getElementById("approval-status-filter"),
    approvalList: document.getElementById("approval-list"),
    refreshApprovalsBtn: document.getElementById("refresh-approvals-btn"),
    refreshAuditBtn: document.getElementById("refresh-audit-btn"),
    auditScopeNote: document.getElementById("audit-scope-note"),
    auditTbody: document.getElementById("audit-tbody")
  };

  function encodeBasicAuth(username, password) {
    const raw = username + ":" + password;
    const bytes = new TextEncoder().encode(raw);
    let binary = "";
    for (let i = 0; i < bytes.length; i += 1) {
      binary += String.fromCharCode(bytes[i]);
    }
    return "Basic " + btoa(binary);
  }

  function showBanner(message, kind) {
    if (!message) {
      els.statusBanner.hidden = true;
      els.statusBanner.textContent = "";
      els.statusBanner.className = "banner";
      return;
    }
    els.statusBanner.hidden = false;
    els.statusBanner.textContent = message;
    els.statusBanner.className = "banner banner-" + (kind || "info");
  }

  function clearChildren(node) {
    while (node.firstChild) {
      node.removeChild(node.firstChild);
    }
  }

  function abortAllRequests() {
    for (const controller of state.activeControllers) {
      try {
        controller.abort();
      } catch (_err) {
        // Ignore abort errors.
      }
    }
    state.activeControllers.clear();
    state.activeStreamController = null;
    els.chatSendBtn.disabled = false;
    els.chatCancelBtn.disabled = true;
  }

  function resetUiPanels() {
    clearChildren(els.chatMessages);
    clearChildren(els.approvalList);
    clearChildren(els.auditTbody);
    els.chatInput.value = "";
    els.userSummary.textContent = "";
    els.streamMeta.textContent = "";
    els.auditScopeNote.textContent = "";
  }

  function isCurrentGeneration(gen) {
    return gen === state.sessionGeneration;
  }

  async function apiFetch(url, options, gen) {
    const controller = new AbortController();
    state.activeControllers.add(controller);
    const headers = Object.assign(
      {
        "X-Requested-With": "XMLHttpRequest"
      },
      options && options.headers ? options.headers : {}
    );
    if (state.authHeader) {
      headers.Authorization = state.authHeader;
    }
    try {
      const response = await fetch(url, Object.assign({}, options, { headers, signal: controller.signal }));
      if (!isCurrentGeneration(gen)) {
        return null;
      }
      return response;
    } finally {
      state.activeControllers.delete(controller);
    }
  }

  async function loadDevAccountsIfAvailable(gen) {
    try {
      const res = await apiFetch("/api/dev/accounts", { method: "GET" }, gen);
      if (!res || !res.ok || !isCurrentGeneration(gen)) {
        return;
      }
      const accounts = await res.json();
      if (!Array.isArray(accounts) || !isCurrentGeneration(gen)) {
        return;
      }
      const selected = els.accountPreset.value;
      clearChildren(els.accountPreset);
      const placeholder = document.createElement("option");
      placeholder.value = "";
      placeholder.textContent = "-- 直接入力または選択 --";
      els.accountPreset.appendChild(placeholder);
      for (const acc of accounts) {
        const opt = document.createElement("option");
        opt.value = acc.username;
        opt.textContent = acc.username + " (" + acc.deptCode + " / " + acc.roleName + ")";
        els.accountPreset.appendChild(opt);
      }
      els.accountPreset.value = selected;
    } catch (_err) {
      // Optional dev-only metadata endpoint.
    }
  }

  async function handleLogin(event) {
    event.preventDefault();
    const username = els.usernameInput.value.trim();
    const credential = els.passwordInput.value;
    if (!username || !credential) {
      showBanner("ユーザー名とパスワードを入力してください。", "warn");
      return;
    }

    abortAllRequests();
    resetUiPanels();
    state.sessionGeneration += 1;
    const gen = state.sessionGeneration;
    state.authHeader = encodeBasicAuth(username, credential);
    state.currentUser = null;
    els.workspace.hidden = true;
    els.userBadge.hidden = true;

    try {
      const res = await apiFetch("/api/auth/me", { method: "GET" }, gen);
      if (!res || !isCurrentGeneration(gen)) {
        return;
      }
      if (res.status === 401) {
        state.authHeader = null;
        showBanner("認証に失敗しました。ユーザー名またはパスワードを確認してください。", "error");
        return;
      }
      if (!res.ok) {
        state.authHeader = null;
        showBanner("認証確認エラー: HTTP " + res.status, "error");
        return;
      }
      const user = await res.json();
      if (!isCurrentGeneration(gen)) {
        return;
      }
      state.currentUser = user;
      els.userSummary.textContent = user.username + " | " + user.deptCode + " | Lv." + user.roleLevel + " (" + user.roleName + ")";
      els.userBadge.hidden = false;
      els.workspace.hidden = false;
      showBanner("アカウント「" + user.username + "」でログインしました。", "info");
      await Promise.all([
        loadDevAccountsIfAvailable(gen),
        loadApprovals(gen),
        loadAuditLogs(gen)
      ]);
    } catch (err) {
      if (err && err.name === "AbortError") {
        return;
      }
      if (isCurrentGeneration(gen)) {
        state.authHeader = null;
        showBanner("通信エラーが発生しました。", "error");
      }
    }
  }

  function handleLogout() {
    abortAllRequests();
    state.sessionGeneration += 1;
    state.authHeader = null;
    state.currentUser = null;
    els.passwordInput.value = "";
    resetUiPanels();
    els.workspace.hidden = true;
    els.userBadge.hidden = true;
    showBanner("メモリ上の認証情報を消去しました。（ブラウザの Basic 認証キャッシュが残る場合はタブを閉じてください）", "info");
  }

  function appendChatMessage(role, initialText) {
    const box = document.createElement("div");
    box.className = "msg " + (role === "user" ? "msg-user" : "msg-assistant");
    const textNode = document.createElement("div");
    textNode.textContent = initialText;
    box.appendChild(textNode);
    els.chatMessages.appendChild(box);
    els.chatMessages.scrollTop = els.chatMessages.scrollHeight;
    return { box, textNode };
  }

  function appendCitations(msgBox, citations) {
    if (!Array.isArray(citations) || citations.length === 0) {
      return;
    }
    const wrapper = document.createElement("div");
    wrapper.className = "citations-box";
    const title = document.createElement("div");
    title.textContent = "参照出典:";
    wrapper.appendChild(title);
    const list = document.createElement("ul");
    for (const c of citations) {
      const li = document.createElement("li");
      li.textContent = c.documentTitle + " (p." + c.pageNumber + ", chunk #" + c.chunkId + ")";
      list.appendChild(li);
    }
    wrapper.appendChild(list);
    msgBox.appendChild(wrapper);
  }

  async function handleChatSubmit(event) {
    event.preventDefault();
    if (!state.authHeader || state.activeStreamController) {
      return;
    }
    const query = els.chatInput.value.trim();
    if (!query) {
      return;
    }

    const gen = state.sessionGeneration;
    appendChatMessage("user", query);
    const assistantMsg = appendChatMessage("assistant", "");
    els.chatInput.value = "";
    els.streamMeta.textContent = "接続中...";
    els.chatSendBtn.disabled = true;
    els.chatCancelBtn.disabled = false;

    const controller = new AbortController();
    state.activeStreamController = controller;
    state.activeControllers.add(controller);

    try {
      const response = await fetch("/api/assistant/stream", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "Accept": "text/event-stream",
          "X-Requested-With": "XMLHttpRequest",
          "Authorization": state.authHeader
        },
        body: JSON.stringify({ query }),
        signal: controller.signal
      });
      if (!isCurrentGeneration(gen)) {
        return;
      }
      if (!response.ok) {
        let detail = "HTTP " + response.status;
        if (response.status === 400) {
          detail = "入力が検証ルールまたはインジェクション防御により拒否されました。(400)";
        } else if (response.status === 429) {
          detail = "同時ストリーミング上限に達しました。完了後に再実行してください。(429)";
        } else if (response.status === 503) {
          detail = "サーバーの処理枠が混雑しています。(503)";
        } else if (response.status === 401) {
          detail = "認証が必要です。(401)";
        }
        assistantMsg.textNode.textContent = detail;
        els.streamMeta.textContent = "エラー";
        return;
      }

      if (!response.body) {
        assistantMsg.textNode.textContent = "ストリーム応答を受信できませんでした。";
        return;
      }

      const reader = response.body.getReader();
      const decoder = new TextDecoder("utf-8");
      let buffer = "";

      while (true) {
        const step = await reader.read();
        if (!isCurrentGeneration(gen)) {
          return;
        }
        if (step.done) {
          break;
        }
        buffer += decoder.decode(step.value, { stream: true });
        let boundaryMatch = buffer.match(/\r?\n\r?\n/);
        while (boundaryMatch && boundaryMatch.index !== undefined) {
          const rawEvent = buffer.slice(0, boundaryMatch.index);
          buffer = buffer.slice(boundaryMatch.index + boundaryMatch[0].length);
          processSseEvent(rawEvent, assistantMsg, gen);
          boundaryMatch = buffer.match(/\r?\n\r?\n/);
        }
      }

      await Promise.all([loadApprovals(gen), loadAuditLogs(gen)]);
    } catch (err) {
      if (err && err.name === "AbortError") {
        if (isCurrentGeneration(gen)) {
          els.streamMeta.textContent = "中断しました";
        }
        return;
      }
      if (isCurrentGeneration(gen)) {
        assistantMsg.textNode.textContent = "ストリーム通信中にエラーが発生しました。";
        els.streamMeta.textContent = "通信エラー";
      }
    } finally {
      state.activeControllers.delete(controller);
      if (state.activeStreamController === controller) {
        state.activeStreamController = null;
      }
      if (isCurrentGeneration(gen)) {
        els.chatSendBtn.disabled = false;
        els.chatCancelBtn.disabled = true;
      }
    }
  }

  function processSseEvent(rawEvent, assistantMsg, gen) {
    if (!isCurrentGeneration(gen) || !rawEvent.trim()) {
      return;
    }
    const lines = rawEvent.split(/\r?\n/);
    let eventName = "message";
    const dataLines = [];
    for (const line of lines) {
      if (line.startsWith(":")) {
        continue;
      }
      if (line.startsWith("event:")) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith("data:")) {
        dataLines.push(line.slice(5).trimStart());
      }
    }
    if (dataLines.length === 0) {
      return;
    }
    let payload;
    try {
      payload = JSON.parse(dataLines.join("\n"));
    } catch (_err) {
      return;
    }

    if (eventName === "meta") {
      els.streamMeta.textContent = "intent=" + payload.intent + " | model=" + payload.modelName;
    } else if (eventName === "token") {
      assistantMsg.textNode.textContent += payload.text || "";
      els.chatMessages.scrollTop = els.chatMessages.scrollHeight;
    } else if (eventName === "citations") {
      appendCitations(assistantMsg.box, payload);
    } else if (eventName === "approval_draft") {
      const note = document.createElement("div");
      note.className = "citations-box";
      note.textContent = "HITL 承認起案 #" + payload.id + " (" + payload.actionType + " / " + payload.status + ")";
      assistantMsg.box.appendChild(note);
    } else if (eventName === "done") {
      els.streamMeta.textContent += " | " + payload.latencyMs + "ms";
    } else if (eventName === "error") {
      assistantMsg.textNode.textContent = "エラー: " + (payload.message || "処理に失敗しました。");
      els.streamMeta.textContent = payload.code || "STREAM_FAILED";
    }
  }

  async function loadApprovals(gen) {
    if (!state.authHeader || !isCurrentGeneration(gen)) {
      return;
    }
    const status = els.approvalFilter.value;
    const url = status ? "/api/approvals?status=" + encodeURIComponent(status) + "&limit=50" : "/api/approvals?limit=50";
    try {
      const res = await apiFetch(url, { method: "GET" }, gen);
      if (!res || !isCurrentGeneration(gen)) {
        return;
      }
      if (!res.ok) {
        clearChildren(els.approvalList);
        const errEl = document.createElement("p");
        errEl.className = "meta-text";
        errEl.textContent = "承認一覧の取得に失敗しました (HTTP " + res.status + ")";
        els.approvalList.appendChild(errEl);
        return;
      }
      const items = await res.json();
      if (!isCurrentGeneration(gen)) {
        return;
      }
      renderApprovals(items, gen);
    } catch (err) {
      if (err && err.name === "AbortError") {
        return;
      }
    }
  }

  function renderApprovals(items, gen) {
    clearChildren(els.approvalList);
    if (!Array.isArray(items) || items.length === 0) {
      const empty = document.createElement("p");
      empty.className = "meta-text";
      empty.textContent = "表示対象の承認申請はありません。";
      els.approvalList.appendChild(empty);
      return;
    }
    for (const item of items) {
      const card = document.createElement("div");
      card.className = "approval-item";

      const meta = document.createElement("div");
      meta.className = "approval-meta";
      const left = document.createElement("strong");
      left.textContent = "#" + item.id + " " + item.actionType + " (申請者ID:" + item.requesterId + ")";
      const badge = document.createElement("span");
      badge.className = "status-pill status-" + item.status;
      badge.textContent = item.status;
      meta.appendChild(left);
      meta.appendChild(badge);
      card.appendChild(meta);

      const payload = document.createElement("pre");
      payload.className = "approval-payload";
      payload.textContent = item.payload || "{}";
      card.appendChild(payload);

      if (item.canDecide) {
        const actions = document.createElement("div");
        actions.className = "approval-actions";
        const commentInput = document.createElement("input");
        commentInput.type = "text";
        commentInput.placeholder = "審査コメント（任意）";
        const approveBtn = document.createElement("button");
        approveBtn.type = "button";
        approveBtn.className = "btn btn-ok";
        approveBtn.textContent = "承認";
        approveBtn.addEventListener("click", () => decideApproval(item.id, "approve", commentInput.value, gen));
        const rejectBtn = document.createElement("button");
        rejectBtn.type = "button";
        rejectBtn.className = "btn btn-danger";
        rejectBtn.textContent = "却下";
        rejectBtn.addEventListener("click", () => decideApproval(item.id, "reject", commentInput.value, gen));
        actions.appendChild(commentInput);
        actions.appendChild(approveBtn);
        actions.appendChild(rejectBtn);
        card.appendChild(actions);
      }

      els.approvalList.appendChild(card);
    }
  }

  async function decideApproval(id, action, comment, gen) {
    if (!isCurrentGeneration(gen)) {
      return;
    }
    try {
      const res = await apiFetch("/api/approvals/" + id + "/" + action, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ comment: comment || "" })
      }, gen);
      if (!res || !isCurrentGeneration(gen)) {
        return;
      }
      if (res.status === 409) {
        showBanner("申請 #" + id + " は既に別の操作で処理済みです（409 Conflict）。一覧を更新しました。", "warn");
      } else if (res.status === 403) {
        showBanner("申請 #" + id + " を処理する権限がありません（403 Forbidden）。", "error");
      } else if (!res.ok) {
        showBanner("承認操作エラー: HTTP " + res.status, "error");
      } else {
        showBanner("申請 #" + id + " を" + (action === "approve" ? "承認" : "却下") + "しました。", "info");
      }
      await Promise.all([loadApprovals(gen), loadAuditLogs(gen)]);
    } catch (err) {
      if (err && err.name === "AbortError") {
        return;
      }
      if (isCurrentGeneration(gen)) {
        showBanner("承認操作中に通信エラーが発生しました。", "error");
      }
    }
  }

  async function loadAuditLogs(gen) {
    if (!state.authHeader || !isCurrentGeneration(gen)) {
      return;
    }
    try {
      const res = await apiFetch("/api/audit-logs?limit=50", { method: "GET" }, gen);
      if (!res || !isCurrentGeneration(gen)) {
        return;
      }
      if (!res.ok) {
        clearChildren(els.auditTbody);
        els.auditScopeNote.textContent = "監査ログの取得に失敗しました (HTTP " + res.status + ")";
        return;
      }
      const rows = await res.json();
      if (!isCurrentGeneration(gen)) {
        return;
      }
      renderAuditLogs(rows);
    } catch (err) {
      if (err && err.name === "AbortError") {
        return;
      }
    }
  }

  function renderAuditLogs(rows) {
    clearChildren(els.auditTbody);
    const isAdmin = state.currentUser && state.currentUser.roleName === "ADMIN";
    els.auditScopeNote.textContent = isAdmin
      ? "表示範囲: 全ユーザー（ADMIN 権限）"
      : "表示範囲: 本人分のみ（本文・参照チャンク ID は権限変更後の再露出防止のためマスキング表示）";
    if (!Array.isArray(rows)) {
      return;
    }
    for (const row of rows) {
      const tr = document.createElement("tr");
      const values = [
        String(row.id),
        row.createdAt ? String(row.createdAt).replace("T", " ").slice(0, 19) : "",
        row.username || "",
        (row.deptCode || "") + " / " + String(row.roleLevel),
        row.queryText || "",
        row.responseText || "",
        (row.modelProvider || "") + ":" + (row.modelName || ""),
        row.latencyMs !== null && row.latencyMs !== undefined ? String(row.latencyMs) : ""
      ];
      for (const v of values) {
        const td = document.createElement("td");
        td.textContent = v;
        tr.appendChild(td);
      }
      els.auditTbody.appendChild(tr);
    }
  }

  els.accountPreset.addEventListener("change", () => {
    if (els.accountPreset.value) {
      els.usernameInput.value = els.accountPreset.value;
      els.passwordInput.focus();
    }
  });
  els.loginForm.addEventListener("submit", handleLogin);
  els.logoutBtn.addEventListener("click", handleLogout);
  els.chatForm.addEventListener("submit", handleChatSubmit);
  els.chatCancelBtn.addEventListener("click", () => {
    if (state.activeStreamController) {
      state.activeStreamController.abort();
    }
  });
  els.approvalFilter.addEventListener("change", () => loadApprovals(state.sessionGeneration));
  els.refreshApprovalsBtn.addEventListener("click", () => loadApprovals(state.sessionGeneration));
  els.refreshAuditBtn.addEventListener("click", () => loadAuditLogs(state.sessionGeneration));
})();
