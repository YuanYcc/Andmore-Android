"use strict";
const $ = id => document.getElementById(id);
const token = location.hash.slice(1) || sessionStorage.getItem("andmoreSession") || "";
if (location.hash) {
  sessionStorage.setItem("andmoreSession", token);
  history.replaceState(null, "", location.pathname);
}
let state = null, current = "", activeReply = null, deviceMode = false, noteTimer;
let followChat = true, attachments = [], recentDocuments = [], readingAttachments = false;
const feed = $("feed");
function bottomGap() { return feed.scrollHeight - feed.clientHeight - feed.scrollTop; }
function scrollChatBottom(force = false) {
  if (force) followChat = true;
  if (followChat) feed.scrollTop = feed.scrollHeight;
  $("chat-bottom").hidden = followChat || bottomGap() <= 18;
}
feed.addEventListener("scroll", () => {
  followChat = bottomGap() <= 18;
  $("chat-bottom").hidden = followChat;
}, {passive:true});
$("chat-bottom").onclick = () => scrollChatBottom(true);
const profileNames = {openai:"OpenAI",gemini:"Gemini",compatible:"兼容服务"};
const effortLabels = {"":"默认",none:"关闭",minimal:"最少",low:"低",medium:"中",high:"高",xhigh:"XHIGH",max:"MAX",ultra:"ULTRA"};
async function api(path, method = "GET", body, signal) {
  const headers = {"X-Andmore-Session": token};
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const res = await fetch("/local/" + path, {method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal});
  if (!res.ok) throw new Error((await res.json().catch(() => ({}))).error || "本机服务暂不可用");
  return res;
}
async function get(path, method, body){ return (await api(path,method,body)).json(); }
function notice(text, error = false) {
  $("notice").textContent = text;
  $("notice").className = error ? "error" : "";
  $("notice").hidden = false;
  clearTimeout(noteTimer);
  noteTimer = setTimeout(() => $("notice").hidden = true, 5200);
}
function attempt(action) { return Promise.resolve().then(action).catch(error => notice(error.message, true)); }
async function load(render=true) {
  state = await get("state");
  document.title = "Andmore AI " + state.version;
  if (render){ showHistory(); showChat(); }
  const profile = state.profiles[state.active];
  const label = profile.name || profileNames[profile.provider];
  syncQuickSelection();
  $("current-model").textContent = profile.key_set ? label + " · " + profile.model : label + " · 未配置";
}
function showHistory() {
  const list = $("history"); list.replaceChildren();
  if (!state.history.length) {
    const empty = document.createElement("small");
    empty.className = "history-empty";
    empty.textContent = "还没有历史对话";
    list.append(empty);
  }
  for (const chat of state.history) {
    const row = document.createElement("div"); row.className = "item";
    const btn = document.createElement("button"); btn.className = "pick";
    btn.textContent = chat.title || "未命名对话"; btn.title = btn.textContent;
    btn.setAttribute("aria-selected", String(chat.id === current));
    btn.onclick = () => choose(chat.id);
    const remove = document.createElement("button"); remove.className = "drop";
    remove.setAttribute("aria-label","删除 " + btn.textContent); remove.textContent = "×";
    remove.onclick = () => attempt(async () => {
      if (activeReply || !confirm("删除此对话？")) return;
      await get("history/" + encodeURIComponent(chat.id), "DELETE");
      if (current === chat.id) current = "";
      await load();
    });
    row.append(btn,remove); list.append(row);
  }
}
function bubble(role, text) {
  const block = document.createElement("div");
  block.className = "bubble" + (role === "user" ? " user" : "");
  const body = document.createElement("div");
  body.textContent = text;
  block.append(body);
  feed.append(block);
  return {block, body};
}
function copyAction(block, text, label) {
  const copy = document.createElement("button");
  copy.type = "button";
  copy.className = "bubble-copy";
  copy.textContent = label;
  copy.onclick = () => attempt(async () => {
    await navigator.clipboard.writeText(text());
    notice("已复制到剪贴板");
  });
  block.append(copy);
}
function noteInChat(text, parent = feed) {
  const line = document.createElement("small");
  line.className = "chat-note";
  line.textContent = text;
  parent.append(line);
}
function showChat() {
  const chat = state.history.find(item => item.id === current);
  $("welcome").hidden = Boolean(chat);
  feed.replaceChildren();
  for(const [index,message] of (chat?.messages || []).entries()) {
    if (chat.tools?.[index]?.length) toolSummary(chat.tools[index]);
    if (chat.stopped?.[index] && message.role === "user") noteInChat("已停止");
    const {block, body} = bubble(message.role,message.text);
    if (chat.attachments?.[index]?.length) noteInChat(chat.attachments[index].join(" · "), block);
    copyAction(block, () => body.textContent, message.role === "user" ? "复制消息" : "复制全文");
    if (chat.stopped?.[index] && message.role === "assistant") noteInChat("已停止", block);
  }
  if (chat?.tools?.[chat.messages.length]?.length) toolSummary(chat.tools[chat.messages.length]);
  if (chat?.stopped?.[chat.messages.length]) noteInChat("已停止");
  $("export").disabled = !chat;
  scrollChatBottom(true);
}
function toolSummary(items, box) {
  if (!box) {
    box = document.createElement("details"); box.className = "tool-summary";
    feed.append(box);
  }
  const summary = document.createElement("summary");
  const files = new Set(items.flatMap(item => item.files || []));
  const sources = new Map(items.filter(item => item.url).map(item => [item.url, item.title || item.url]));
  summary.textContent = "工具与文件 · " + items.length + " 项工具" +
    (files.size ? " · " + files.size + " 个文件" : "") +
    (sources.size ? " · " + sources.size + " 条来源" : "");
  const inner = document.createElement("div");
  for (const [label, count] of items.reduce((groups, item) => {
    const label = item.label + (item.error ? " · " + item.error : " · 完成");
    groups.set(label, (groups.get(label) || 0) + 1);
    return groups;
  }, new Map())) {
    const line = document.createElement("div");
    line.textContent = count > 1 ? label + " ×" + count : label;
    inner.append(line);
  }
  for (const path of files) noteInChat(path, inner);
  for (const [url, title] of sources) {
    if (!url.startsWith("https://")) continue;
    const link = document.createElement("a");
    link.href = url; link.target = "_blank"; link.rel = "noopener noreferrer"; link.textContent = title;
    inner.append(link);
  }
  box.replaceChildren(summary,inner);
  return box;
}
function showAttachments() {
  const list = $("chat-files");
  list.replaceChildren();
  list.hidden = !readingAttachments && !attachments.length;
  if (readingAttachments) noteInChat("正在读取附件", list);
  for (const doc of attachments) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = doc.name + " ×";
    button.onclick = () => { attachments = attachments.filter(item => item !== doc); showAttachments(); };
    list.append(button);
  }
  $("send").disabled = readingAttachments;
}
$("chat-attachments").onchange = event => {
  const files = [...event.target.files];
  event.target.value = "";
  if (!files.length) return;
  attempt(async () => {
    if (files.length > 6 || files.reduce((sum,file) => sum + file.size,0) > 1024*1024)
      throw new Error("一次最多选择 6 个文件，合计不得超过 1 MiB");
    readingAttachments = true; showAttachments();
    const conversation = current;
    try {
      const documents = await Promise.all(files.map(async file => {
        try {
          const text = new TextDecoder("utf-8", {fatal:true}).decode(await file.arrayBuffer());
          if (!text.trim() || text.startsWith("%PDF-") || /[\x00-\x08\x0B\x0E-\x1F\x7F-\x9F]/.test(text)) throw new Error();
          return {name:file.name, text};
        } catch {
          throw new Error("无法读取 " + file.name + "，请选择 UTF-8 文本、代码、Markdown 或 CSV 文件");
        }
      }));
      if (conversation === current) attachments = documents;
    } finally { readingAttachments = false; showAttachments(); }
  });
};
function choose(id) {
  if (activeReply) return;
  if (current !== id || !id) { attachments = []; recentDocuments = []; showAttachments(); }
  current = id; view(false); showHistory(); showChat(); $("message").focus();
}
function view(devices) {
  deviceMode = devices;
  $("chat-view").hidden = devices; $("device-view").hidden = !devices;
  $("view-title").textContent = devices ? "跨设备协作" : "工作台";
  $("devices").textContent = devices ? "返回对话" : "设备";
  if (devices) $("devices").setAttribute("aria-current","page");
  else $("devices").removeAttribute("aria-current");
  if (devices) attempt(showDevices);
}
function syncQuickSelection() {
  const select=$("quick-profile");
  select.replaceChildren(...Object.entries(state.profiles).map(([id,p])=>new Option(p.name,id)));
  select.value=state.active;
  const profile=state.profiles[state.active];
  const effort=$("quick-effort");
  effort.replaceChildren(...profile.reasoning_choices.map(value=>new Option("思考·"+effortLabels[value],value)));
  effort.value=profile.reasoning_choices.includes(profile.effort) ? profile.effort : "";
  effort.disabled=profile.reasoning_choices.length===1 || Boolean(activeReply);
  effort.hidden=profile.reasoning_choices.length===1;
  select.disabled=Boolean(activeReply);
}
function showSettings() {
  const choices=$("config-profile");
  choices.replaceChildren(...Object.entries(state.profiles).map(([id,p])=>new Option(p.name,id)),
    new Option("＋ 新增 API 配置","new"));
  choices.value=state.active;
  profileForm();
  $("workspace").value=state.workspace;
  $("file-read-limit").value=state.file_read_mib;
  $("project-tasks").checked=state.project_tasks;
  $("settings-dialog").showModal();
}
function profileForm(usingProvider=false) {
  const id=$("config-profile").value;
  const profile=id==="new" ? state.profiles[usingProvider ? $("provider").value : "compatible"] : state.profiles[id];
  if (!usingProvider) $("config-name").value=id==="new" ? "" : profile.name;
  $("provider").value=profile.provider;
  $("provider").disabled=id!=="new";
  $("read-reasoning").hidden=profile.provider==="gemini";
  $("read-reasoning").disabled=id==="new" || !profile.key_set;
  const presetBase={openai:"https://api.openai.com/v1",gemini:"https://generativelanguage.googleapis.com/v1beta",compatible:""};
  $("base").value=id==="new" ? presetBase[profile.provider] : profile.base;
  $("model").value=id==="new" ? "" : profile.model;
  $("key").value="";
  $("key").placeholder=id!=="new" && profile.key_set ? "已安全保存" : "输入 API Key";
  $("forget").checked=false;
}
async function requestStop(run) {
  run.stop = true;
  if (run.id && !run.stopSent) {
    run.stopSent = true;
    try { await get("chat/stop", "POST", {id:run.id}); }
    catch (error) { run.stopSent = false; throw error; }
  }
}
$("stop").onclick = () => attempt(() => activeReply && requestStop(activeReply));

async function reply() {
  const text = $("message").value.trim();
  if (readingAttachments || !text && !attachments.length) return;
  if (!state.profiles[state.active].key_set) {showSettings();return;}
  if (activeReply?.next) { notice("已有一条引导等待发送"); return; }
  const request = {text, documents:attachments};
  $("message").value = "";
  attachments = []; showAttachments();
  if (activeReply) {
    activeReply.next = request;
    await requestStop(activeReply);
    return;
  }
  await runReply(request);
}

async function runReply({text, documents}) {
  const run = {id:"", stop:false, stopSent:false, next:null};
  activeReply = run; syncQuickSelection();
  $("stop").hidden = false;
  $("send").textContent = "发送引导 ↑";
  $("message").placeholder = "补充引导…";
  $("welcome").hidden = true;
  const user = bubble("user", text || "请阅读并概述本次上传的文件");
  if (documents.length) noteInChat(documents.map(doc => doc.name).join(" · "), user.block);
  copyAction(user.block, () => user.body.textContent, "复制消息");
  const response = bubble("assistant","");
  response.block.hidden = true;
  scrollChatBottom(true);
  let summary = null;
  const logs = [];
  $("chat-status").classList.remove("error");
  $("chat-status").textContent = "正在连接模型";
  let done = false;
  let next = null;
  try {
    const res = await api("chat","POST",{id:current,text,documents:documents.length ? documents : recentDocuments,
      ReusedDocuments: !documents.length});
    const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
    let pending = "";
    while (true) {
      const item = await reader.read();
      if (item.done) break;
      pending += item.value;
      let end;
      while ((end = pending.indexOf("\n")) !== -1) {
        const line = pending.slice(0,end); pending = pending.slice(end+1);
        if (!line) continue;
        const event = JSON.parse(line);
        if (event.id) current = event.id;
        if (event.type === "begin") {
          run.id = event.run_id;
          if (documents.length) recentDocuments = documents;
          if (run.stop) attempt(() => requestStop(run));
        }
        if (event.type === "text") {
          if (bottomGap() > 18) followChat = false;
          response.block.hidden = false;
          response.body.append(event.text);
          scrollChatBottom();
        }
        if (event.type === "tool") $("chat-status").textContent = "工具 · " + event.text;
        if (event.tool) {
          if (bottomGap() > 18) followChat = false;
          logs.push(event.tool); summary = toolSummary(logs, summary);
          if (logs.length === 1) feed.insertBefore(summary,response.block);
          scrollChatBottom();
        }
        if (event.type === "error") throw new Error(event.text);
        if (event.type === "done" || event.type === "stopped") {
          done = true;
          $("chat-status").textContent = event.type === "stopped" ? "已停止" :
            (event.input || event.output ? `Token · 输入 ${event.input || 0} · 输出 ${event.output || 0}` : "");
          if (event.type === "stopped") noteInChat("已停止", response.block.hidden ? feed : response.block);
        }
      }
    }
    if (!done) throw new Error("回复意外中断");
  } catch(error) {
    $("chat-status").classList.add("error");
    $("chat-status").textContent = error.message;
    if (!run.id) {
      user.block.remove();
      $("welcome").hidden = Boolean(current);
      if (!run.next) {
        if (!$("message").value) $("message").value = text;
        if (!attachments.length) { attachments = documents; showAttachments(); }
      }
    }
  } finally {
    if (!response.block.hidden) copyAction(response.block, () => response.body.textContent, "复制全文");
    else response.block.remove();
    try {
      await load(false);
      $("export").disabled = !state.history.some(chat => chat.id === current);
      showHistory();
    } finally {
      next = run.next;
      activeReply = null;
      $("stop").hidden = true;
      $("send").textContent = "发送 ↑";
      $("message").placeholder = "给 Andmore 发消息";
      syncQuickSelection();
      scrollChatBottom();
      if (next) await runReply(next);
    }
  }
}
async function showDevices() {
  const logged = Boolean(state.email);
  const capabilities = !logged && state.server ? await get("account-status") : null;
  const registrationOpen = Boolean(capabilities?.registration_open);
  $("login-form").hidden = logged || !state.server; $("logout").hidden = !logged; $("task-form").hidden = !logged;
  $("email-submit").textContent = registrationOpen ? "登录或注册" : "登录";
  $("remote-settings").hidden = !logged || !state.project_tasks;
  $("admin-connect").hidden = logged;
  $("account-state").textContent = logged ? `${state.email} · ${state.device.name}` :
    registrationOpen ? "使用邮箱验证码登录或注册。" :
    capabilities?.online ? "已有账号可用邮箱登录。注册暂未开放。" : "设备连接服务暂不可用，注册暂未开放。";
  if (!logged) {
    $("tasks").classList.add("empty");
    $("tasks").textContent = "登录后查看任务。";
    return;
  }
  const [targets,tasks] = await Promise.all([get("devices"),get("tasks")]);
  const select = $("target"), previous = select.value;
  const remote = $("remote-sender"), selected = remote.dataset.dirty ? remote.value : state.remote_sender;
  select.replaceChildren(new Option("选择目标设备",""));
  remote.replaceChildren(new Option("关闭自动接收",""));
  for (const device of targets.filter(d => d.id !== state.device.id)){
    const label = device.platform === "android" ? "Android" : "Windows";
    const online = Date.now() - device.seen_at < 30000 ? "在线" : "离线";
    select.add(new Option(`${device.name} · ${label} · ${online}`,device.id));
    remote.add(new Option(`${device.name} · ${label}`,device.id));
  }
  if ([...select.options].some(x => x.value === previous)) select.value = previous;
  remote.value = [...remote.options].some(x => x.value === selected) ? selected : "";
  const statuses = {pending:"待接收",running:"处理中",rejected:"已拒绝",done:"已完成",failed:"失败",expired:"已过期"};
  $("tasks").replaceChildren();
  $("tasks").classList.toggle("empty", !tasks.length);
  if (!tasks.length) $("tasks").textContent = "暂无跨设备任务";
  for (const task of tasks) {
    const block = document.createElement("article"); block.className = "task";
    const status = document.createElement("div"); status.className = "status";
    status.textContent = (task.target === state.device.id ? "收到" : "发出") + " · " + (statuses[task.status] || task.status);
    const prompt = document.createElement("p"); prompt.textContent = task.prompt; block.append(status,prompt);
    if (task.result) { const result=document.createElement("p");result.textContent=task.result;block.append(result); }
    if (task.target === state.device.id && task.status === "pending") {
      const confirmButton = document.createElement("button"); confirmButton.className="primary";confirmButton.textContent="同意并执行";
      const reject = document.createElement("button");reject.textContent="拒绝";
      confirmButton.onclick = () => attempt(async () => {
        confirmButton.disabled=true;reject.disabled=true;
        try{await get("accept","POST",{id:task.id});await load(false);showHistory();await showDevices();}
        finally{confirmButton.disabled=false;reject.disabled=false;}
      });
      reject.onclick = () => attempt(async () => {await get("reject","POST",{id:task.id});await showDevices();});
      block.append(confirmButton,reject);
    }
    $("tasks").append(block);
  }
}
$("new-chat").onclick = () => choose("");
$("devices").onclick = () => view(!deviceMode);
$("device-card").onclick = () => view(true);
$("refresh").onclick = () => attempt(showDevices);
$("settings").onclick = showSettings;
$("close-settings").onclick = () => $("settings-dialog").close();
$("config-profile").onchange=()=>profileForm();
$("provider").onchange=()=>profileForm(true);
$("read-reasoning").onclick=()=>attempt(async()=>{
  const id=$("config-profile").value, saved=state.profiles[id];
  if (!saved?.key_set || saved.base!==$("base").value.trim() || saved.model!==$("model").value.trim() || $("key").value)
    throw new Error("请先保存当前 API 配置和密钥");
  const result=await get("profile/reasoning","POST",{id});
  await load(false);
  notice(result.declared ? "已读取服务声明的思考档位" : "模型目录未声明档位，已使用可确认的模型规格");
});
$("quick-profile").onchange=()=>attempt(async()=>{await get("profile","PATCH",{id:$("quick-profile").value});await load(false);});
$("quick-effort").onchange=()=>attempt(async()=>{await get("profile","PATCH",{id:state.active,effort:$("quick-effort").value});await load(false);});
$("settings-form").onsubmit = e => {e.preventDefault();attempt(async () => {
  const selected=$("config-profile").value;
  await get("profile","PUT",{id:selected==="new" ? crypto.randomUUID() : selected,name:$("config-name").value,
    provider:$("provider").value,base:$("base").value,model:$("model").value,key:$("key").value,forget:$("forget").checked});
  await get("workspace","PUT",{path:$("workspace").value,file_read_mib:Number($("file-read-limit").value),project_tasks:$("project-tasks").checked});
  $("key").value="";$("settings-dialog").close();await load();notice("设置已保存");
});};
$("composer").onsubmit = e => {e.preventDefault();attempt(reply);};
$("message").onkeydown = e => {if(e.key === "Enter" && !e.shiftKey && !e.isComposing){e.preventDefault();attempt(reply);}};
for (const btn of document.querySelectorAll("[data-prompt]")) btn.onclick=() => {$("message").value=btn.dataset.prompt;$("message").focus();};
$("send-code").onclick = () => attempt(async () => {
  if (!$("email").reportValidity()) return;
  await get("code","POST",{email:$("email").value});notice("验证码已发送");
});
$("login-form").onsubmit = e => {e.preventDefault();attempt(async () => {
  await get("login","POST",{email:$("email").value,code:$("code").value,name:$("device-name").value});
  $("code").value=""; await load(false);await showDevices();
});};
$("admin-connect").onclick=()=>{
  $("connection-value").value=state.server;
  $("connection-dialog").showModal();
};
$("close-connection").onclick=()=>$("connection-dialog").close();
$("connection-form").onsubmit=e=>{e.preventDefault();attempt(async()=>{
  const address=$("connection-value").value.trim();
  await get("account-connection","PUT",{server:address}); $("connection-dialog").close();
  await load(false);await showDevices();
});};
$("logout").onclick=()=>attempt(async()=>{await get("logout","POST");await load(false);await showDevices();});
$("remote-sender").onchange=()=>{$("remote-sender").dataset.dirty="true";};
$("remote-settings").onsubmit=e=>{e.preventDefault();attempt(async()=>{
  await get("remote-settings","PUT",{sender:$("remote-sender").value});
  delete $("remote-sender").dataset.dirty;
  await load(false);await showDevices();notice("远程接收设置已保存");
});};
$("task-form").onsubmit=e=>{e.preventDefault();attempt(async()=>{await get("tasks","POST",{target:$("target").value,prompt:$("task-text").value});$("task-text").value="";await showDevices();});};
$("exit").onclick=()=>attempt(async()=>{await get("exit","POST");document.body.replaceChildren(document.createTextNode("Andmore 已退出"));});
$("import").onchange=()=>attempt(async()=>{
  if(activeReply) return;
  const file=$("import").files[0];$("import").value="";
  if(!file)return;
  if(file.size>2*1024*1024)throw new Error("对话文件超过 2 MB");
  const row=await get("history/import","POST",JSON.parse(await file.text()));
  current=row.id;await load();view(false);notice("对话已导入");
});
$("export").onclick=()=>attempt(async()=>{
  const chat=state.history.find(c=>c.id===current);
  if(!chat || activeReply)return;
  const {format,title,updated,messages}=chat;
  const blob=new Blob([JSON.stringify({format,title,updated,messages},null,2)],{type:"application/json"});
  const url=URL.createObjectURL(blob);
  const a=document.createElement("a");a.href=url;a.download="Andmore-对话.json";a.click();
  setTimeout(()=>URL.revokeObjectURL(url),2000);
});
let polling=false;
setInterval(()=>{
  if (!deviceMode || !state?.email || polling || document.hidden) return;
  polling=true;
  load(false).then(()=>{showHistory();return showDevices();}).catch(()=>{}).finally(()=>polling=false);
},10000);
window.AndmoreAppearance.init({
  load:() => get("appearance"),
  save:value => get("appearance","PUT",value),
  notice
});
attempt(load);
