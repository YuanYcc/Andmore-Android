package main

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"embed"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"maps"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"

	"andmore.local/companion/bridge"
)

//go:embed web/*
var webFiles embed.FS

const desktopVersion = "1.2.2"

var defaultServerURL string
var profileID = regexp.MustCompile(`^[a-z0-9-]{1,64}$`)

type toolReceipt struct {
	Label string   `json:"label"`
	Error string   `json:"error,omitempty"`
	Files []string `json:"files,omitempty"`
	URL   string   `json:"url,omitempty"`
	Title string   `json:"title,omitempty"`
}

type record struct {
	ID string `json:"id"`
	bridge.Conversation
	Tools       map[int][]toolReceipt `json:"tools,omitempty"`
	Stopped     map[int]bool          `json:"stopped,omitempty"`
	Attachments map[int][]string      `json:"attachments,omitempty"`
}
type appData struct {
	Appearance   *appearanceSettings `json:"appearance,omitempty"`
	Profiles     map[string]profile  `json:"profiles"`
	Active       string              `json:"active"`
	Workspace    string              `json:"workspace"`
	FileReadMiB  int                 `json:"file_read_mib,omitempty"`
	ProjectTasks bool                `json:"project_tasks,omitempty"`
	RemoteSender string              `json:"remote_sender,omitempty"`
	Server       string              `json:"server"`
	Account      bridge.Session      `json:"account"`
	History      []record            `json:"history"`
}
type app struct {
	mu           sync.Mutex
	data         appData
	save         func(appData) error
	busy         chan struct{}
	key          string
	close        func()
	remoteCancel context.CancelFunc
	chatCancel   context.CancelFunc
	chatID       string
}

func id() string {
	var b [24]byte
	if _, err := rand.Read(b[:]); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b[:])
}
func initData() appData { return appData{Profiles: defaults(), Active: "openai", History: []record{}} }
func bound(value string, n int) string {
	chars := []rune(value)
	if len(chars) > n {
		return string(chars[:n])
	}
	return value
}

func jsonRead(w http.ResponseWriter, r *http.Request, v any) bool {
	return jsonReadLimit(w, r, v, bridge.BodyLimit)
}
func jsonReadLimit(w http.ResponseWriter, r *http.Request, v any, limit int64) bool {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	if dec.Decode(v) != nil {
		sendError(w, 400, "请求数据格式无效")
		return false
	}
	var extra json.RawMessage
	if dec.Decode(&extra) != io.EOF {
		sendError(w, 400, "请求数据格式无效")
		return false
	}
	return true
}
func send(w http.ResponseWriter, n int, body any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(n)
	_ = json.NewEncoder(w).Encode(body)
}
func sendError(w http.ResponseWriter, n int, error string) {
	send(w, n, map[string]string{"error": error})
}

func (a *app) handler(host string) http.Handler {
	router := http.NewServeMux()
	web, _ := fs.Sub(webFiles, "web")
	router.Handle("GET /", http.FileServerFS(web))
	a.api(router)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Cache-Control", "no-store")
		if r.Host != host {
			sendError(w, 403, "无效的本机会话")
			return
		}
		if strings.HasPrefix(r.URL.Path, "/local/") &&
			(subtle.ConstantTimeCompare([]byte(r.Header.Get("X-Andmore-Session")), []byte(a.key)) != 1 ||
				r.Header.Get("Origin") != "" && r.Header.Get("Origin") != "http://"+host) {
			sendError(w, 403, "本机授权无效，请重新打开 Andmore")
			return
		}
		router.ServeHTTP(w, r)
	})
}
func (a *app) api(m *http.ServeMux) {
	m.HandleFunc("GET /local/state", a.state)
	m.HandleFunc("GET /local/appearance", a.appearance)
	m.HandleFunc("PUT /local/appearance", a.appearance)
	m.HandleFunc("PUT /local/profile", a.profile)
	m.HandleFunc("PATCH /local/profile", a.selectProfile)
	m.HandleFunc("POST /local/profile/reasoning", a.readReasoningLevels)
	m.HandleFunc("PUT /local/account-connection", a.accountConnection)
	m.HandleFunc("GET /local/account-status", a.accountStatus)
	m.HandleFunc("PUT /local/workspace", a.workspace)
	m.HandleFunc("POST /local/chat", a.chat)
	m.HandleFunc("POST /local/chat/stop", a.stopChat)
	m.HandleFunc("DELETE /local/history/{id}", a.delete)
	m.HandleFunc("POST /local/history/import", a.importConversation)
	m.HandleFunc("POST /local/code", a.sendCode)
	m.HandleFunc("POST /local/login", a.login)
	m.HandleFunc("POST /local/logout", a.logout)
	m.HandleFunc("GET /local/devices", a.devices)
	m.HandleFunc("GET /local/tasks", a.tasks)
	m.HandleFunc("POST /local/tasks", a.queue)
	m.HandleFunc("POST /local/reject", a.reject)
	m.HandleFunc("POST /local/accept", a.accept)
	m.HandleFunc("PUT /local/remote-settings", a.remoteSettings)
	m.HandleFunc("POST /local/exit", func(w http.ResponseWriter, r *http.Request) { send(w, 200, map[string]bool{"ok": true}); go a.close() })
}
func (a *app) commit(next appData) error {
	if err := a.save(next); err != nil {
		return errors.New("本机加密存储写入失败")
	}
	a.data = next
	return nil
}
func (a *app) state(w http.ResponseWriter, r *http.Request) {
	a.mu.Lock()
	defer a.mu.Unlock()
	profiles := map[string]any{}
	for key, p := range a.data.Profiles {
		p = p.normalized(key)
		profiles[key] = map[string]any{"name": p.Name, "provider": p.Provider, "base": p.Base, "model": p.Model, "key_set": p.Key != "",
			"effort": p.Effort, "reasoning_choices": p.reasoningChoices()}
	}
	email := ""
	if a.data.Account.Token != "" {
		email = a.data.Account.Email
	}
	send(w, 200, map[string]any{"version": desktopVersion, "profiles": profiles, "active": a.data.Active, "workspace": a.data.Workspace,
		"file_read_mib": effectiveTextReadMiB(a.data.FileReadMiB),
		"project_tasks": a.data.ProjectTasks, "remote_sender": a.data.RemoteSender, "remote_running": a.remoteCancel != nil,
		"server": a.serverAddress(), "email": email, "device": a.data.Account.Device, "history": a.data.History})
}
func (a *app) profile(w http.ResponseWriter, r *http.Request) {
	var input struct {
		ID, Name, Provider, Base, Model, Key string
		Forget                               bool
	}
	if !jsonRead(w, r, &input) {
		return
	}
	if _, err := modelURL(input.Base); err != nil || !modelName.MatchString(input.Model) {
		sendError(w, 400, "请填写有效 API 地址和模型名称")
		return
	}
	if len(input.Key) > 12000 || strings.ContainsAny(input.Key, "\r\n") {
		sendError(w, 400, "API Key 格式无效")
		return
	}
	input.Name = strings.TrimSpace(input.Name)
	if !profileID.MatchString(input.ID) || input.Name == "" || len([]rune(input.Name)) > 42 || defaults()[input.Provider].Provider == "" {
		sendError(w, 400, "请填写有效的配置名称和模型供应商")
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	profiles := maps.Clone(next.Profiles)
	p, exists := profiles[input.ID]
	if exists && p.normalized(input.ID).Provider != input.Provider {
		sendError(w, 400, "切换供应商时请新增一条配置")
		return
	}
	for key, saved := range profiles {
		if key != input.ID && strings.EqualFold(saved.normalized(key).Name, input.Name) {
			sendError(w, 400, "已有同名 API 配置")
			return
		}
	}
	address := strings.TrimSpace(input.Base)
	if exists && p.Key != "" && !input.Forget && strings.TrimSpace(input.Key) == "" &&
		!sameModelOrigin(p.normalized(input.ID).Base, address) {
		sendError(w, http.StatusBadRequest, "更换 API 服务器时，请重新输入该服务器的 API Key")
		return
	}
	if p.Base != address || p.Model != input.Model || input.Forget || strings.TrimSpace(input.Key) != "" {
		p.DeclaredEfforts = nil
	}
	p.Name, p.Provider, p.Base, p.Model = input.Name, input.Provider, address, input.Model
	if !slices.Contains(p.reasoningChoices(), p.Effort) {
		p.Effort = ""
	}
	if input.Forget {
		p.Key = ""
	} else if strings.TrimSpace(input.Key) != "" {
		p.Key = strings.TrimSpace(input.Key)
	}
	profiles[input.ID] = p
	next.Profiles, next.Active = profiles, input.ID
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]bool{"saved": true})
}

func (a *app) selectProfile(w http.ResponseWriter, r *http.Request) {
	var in struct {
		ID     string
		Effort *string
	}
	if !jsonRead(w, r, &in) {
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	p, ok := next.Profiles[in.ID]
	if !ok {
		sendError(w, 400, "找不到 API 配置")
		return
	}
	if in.Effort != nil {
		p = p.normalized(in.ID)
		if !slices.Contains(p.reasoningChoices(), *in.Effort) {
			sendError(w, 400, "当前模型不支持这档思考强度")
			return
		}
		p.Effort = *in.Effort
		next.Profiles = maps.Clone(next.Profiles)
		next.Profiles[in.ID] = p
	}
	next.Active = in.ID
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]bool{"saved": true})
}

func (a *app) workspace(w http.ResponseWriter, r *http.Request) {
	var input struct {
		Path         string
		FileReadMiB  *int  `json:"file_read_mib"`
		ProjectTasks *bool `json:"project_tasks"`
	}
	if !jsonRead(w, r, &input) {
		return
	}
	p := strings.TrimSpace(input.Path)
	if p != "" {
		if !filepath.IsAbs(p) || strings.HasPrefix(p, "\\\\") {
			sendError(w, 400, "请输入本机目录的完整路径")
			return
		}
		f, err := os.OpenRoot(p)
		if err != nil {
			sendError(w, 400, "该工作目录不可访问")
			return
		}
		f.Close()
		p = filepath.Clean(p)
	}
	if input.ProjectTasks != nil && *input.ProjectTasks {
		userDir, _ := os.UserHomeDir()
		if p == "" || filepath.Dir(p) == p || strings.EqualFold(p, userDir) {
			sendError(w, 400, "请用明确的项目目录开启后台任务")
			return
		}
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	next.Workspace = p
	if p != a.data.Workspace {
		next.ProjectTasks = false
		next.RemoteSender = ""
	}
	if input.ProjectTasks != nil {
		next.ProjectTasks = *input.ProjectTasks && p != ""
	}
	if !next.ProjectTasks {
		next.RemoteSender = ""
	}
	if input.FileReadMiB != nil {
		next.FileReadMiB = effectiveTextReadMiB(*input.FileReadMiB)
	}
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	if next.RemoteSender == "" && a.remoteCancel != nil {
		a.remoteCancel()
	}
	send(w, 200, map[string]bool{"saved": true})
}
func (a *app) delete(w http.ResponseWriter, r *http.Request) {
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	next.History = []record{}
	for _, c := range a.data.History {
		if c.ID != r.PathValue("id") {
			next.History = append(next.History, c)
		}
	}
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]bool{"deleted": true})
}
func (a *app) importConversation(w http.ResponseWriter, r *http.Request) {
	var c bridge.Conversation
	if !jsonRead(w, r, &c) {
		return
	}
	if !c.Valid() {
		sendError(w, 400, "文件不是支持的 Andmore 对话格式")
		return
	}
	if c.Updated <= 0 {
		c.Updated = time.Now().UnixMilli()
	}
	if c.Title == "" {
		c.Title = "导入的对话"
	}
	record := record{ID: id(), Conversation: c}
	if err := a.saveRecord(record); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, record)
}
func (a *app) saveRecord(c record) error {
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	next.History = []record{c}
	for _, old := range a.data.History {
		if old.ID != c.ID && len(next.History) < 100 {
			next.History = append(next.History, old)
		}
	}
	return a.commit(next)
}
func (a *app) snapshot() (string, profile, workspaceAccess, bridge.Client, bridge.Session) {
	a.mu.Lock()
	defer a.mu.Unlock()
	d := a.data
	p := d.Profiles[d.Active].normalized(d.Active)
	return p.Provider, p, workspaceAccess{path: d.Workspace, readLimitMiB: d.FileReadMiB, projectTasks: d.ProjectTasks},
		bridge.Client{Base: a.serverAddress(), Token: d.Account.Token}, d.Account
}
func (a *app) lock(w http.ResponseWriter) bool {
	select {
	case a.busy <- struct{}{}:
		return true
	default:
		sendError(w, 409, "正在处理另一个任务")
		return false
	}
}
func streamWriter(w http.ResponseWriter) func(streamEvent) error {
	w.Header().Set("Content-Type", "application/x-ndjson; charset=utf-8")
	out := json.NewEncoder(w)
	flusher := http.NewResponseController(w)
	return func(event streamEvent) error {
		if err := out.Encode(event); err != nil {
			return err
		}
		return flusher.Flush()
	}
}
func (a *app) stopChat(w http.ResponseWriter, r *http.Request) {
	var input struct{ ID string }
	if !jsonRead(w, r, &input) {
		return
	}
	a.mu.Lock()
	cancel := a.chatCancel
	matches := a.chatID == input.ID && cancel != nil
	a.mu.Unlock()
	if matches {
		cancel()
	}
	send(w, 200, map[string]bool{"stopping": matches})
}

func (a *app) chat(w http.ResponseWriter, r *http.Request) {
	var input struct {
		ID, Text        string
		Documents       []chatDocument
		ReusedDocuments bool
	}
	if !jsonReadLimit(w, r, &input, 8<<20) {
		return
	}
	text := strings.TrimSpace(input.Text)
	if text == "" && len(input.Documents) > 0 && !input.ReusedDocuments {
		text = "请阅读并概述本次上传的文件"
	}
	if text == "" || len([]rune(text)) > 8000 {
		sendError(w, 400, "请输入 8000 字以内的消息")
		return
	}
	if !a.lock(w) {
		return
	}
	released := false
	defer func() {
		if !released {
			<-a.busy
		}
	}()
	provider, conf, folder, _, _ := a.snapshot()
	prompt, names, err := prepareChatDocuments(text, conf.Model, input.Documents)
	if err != nil {
		sendError(w, 400, err.Error())
		return
	}
	c := record{ID: id(), Conversation: bridge.Conversation{Format: bridge.HistoryFormat, Title: bound(text, 54)}}
	runID := id()
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	a.mu.Lock()
	for _, previous := range a.data.History {
		if previous.ID == input.ID {
			c = previous
			break
		}
	}
	a.chatID, a.chatCancel = runID, cancel
	a.mu.Unlock()
	clearChat := func() {
		a.mu.Lock()
		if a.chatID == runID {
			a.chatID, a.chatCancel = "", nil
		}
		a.mu.Unlock()
	}
	defer func() {
		if !released {
			clearChat()
		}
	}()
	// 留下继续对话所需的文本和证据。实际附件正文只加入本轮模型输入。
	c.Messages = append(append([]bridge.Message{}, c.Messages...), bridge.Message{Role: "user", Text: text})
	c.Updated = time.Now().UnixMilli()
	removed := max(0, len(c.Messages)-199)
	c.Messages = c.Messages[removed:]
	c.Tools = shiftTurnMetadata(c.Tools, removed)
	c.Stopped = shiftTurnMetadata(c.Stopped, removed)
	c.Attachments = shiftTurnMetadata(c.Attachments, removed)
	if len(names) > 0 && !input.ReusedDocuments {
		c.Attachments[len(c.Messages)-1] = names
	}
	emit := streamWriter(w)
	if err := emit(streamEvent{Type: "begin", ID: c.ID, RunID: runID}); err != nil {
		_ = a.saveRecord(c)
		return
	}
	since := max(0, len(c.Messages)-24)
	contextMessages := append([]bridge.Message{}, c.Messages[since:]...)
	contextMessages[len(contextMessages)-1].Text = prompt
	var log []toolReceipt
	answer, use, err := ask(ctx, provider, conf, contextMessages, folder, func(event streamEvent) error {
		if event.Tool != nil && len(log) < 48 {
			log = append(log, *event.Tool)
		}
		return emit(event)
	})
	stopped := errors.Is(ctx.Err(), context.Canceled)
	if len(log) > 0 {
		c.Tools[len(c.Messages)] = log
	}
	if stopped {
		c.Stopped[len(c.Messages)] = true
	}
	if answer != "" {
		c.Messages = append(c.Messages, bridge.Message{Role: "assistant", Text: answer})
	}
	errSave := a.saveRecord(c)
	clearChat()
	<-a.busy
	released = true
	switch {
	case errSave != nil:
		_ = emit(streamEvent{Type: "error", Text: errSave.Error()})
	case stopped:
		_ = emit(streamEvent{Type: "stopped", ID: c.ID})
	case err != nil:
		_ = emit(streamEvent{Type: "error", Text: err.Error()})
	default:
		_ = emit(streamEvent{Type: "done", ID: c.ID, Input: use.in, Output: use.out})
	}
}

func shiftTurnMetadata[T any](previous map[int]T, removed int) map[int]T {
	shifted := make(map[int]T, len(previous))
	for i, value := range previous {
		if i >= removed {
			shifted[i-removed] = value
		}
	}
	return shifted
}

func (a *app) serverAddress() string {
	if a.data.Server != "" {
		return a.data.Server
	}
	return defaultServerURL
}

func (a *app) accountStatus(w http.ResponseWriter, r *http.Request) {
	_, _, _, client, _ := a.snapshot()
	var status struct {
		RegistrationOpen bool `json:"registration_open"`
	}
	if client.Base != "" {
		client.Token = ""
		if err := client.Do(r.Context(), "GET", "health", nil, &status); err != nil {
			send(w, 200, map[string]bool{"registration_open": false, "online": false})
			return
		}
	}
	send(w, 200, map[string]bool{"registration_open": status.RegistrationOpen, "online": client.Base != ""})
}

func (a *app) accountConnection(w http.ResponseWriter, r *http.Request) {
	var in struct{ Server string }
	if !jsonRead(w, r, &in) {
		return
	}
	address := strings.TrimRight(strings.TrimSpace(in.Server), "/")
	c := bridge.Client{Base: address}
	var info struct {
		Service string
		API     int
	}
	if err := c.Do(r.Context(), "GET", "health", nil, &info); err != nil || info.Service != "andmore" || info.API != 1 {
		sendError(w, 400, "找不到支持此版本的账号服务")
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	if next.Account.Token != "" {
		sendError(w, 409, "请先退出当前账号")
		return
	}
	if address != a.serverAddress() {
		next.Account = bridge.Session{}
	}
	next.Server = address
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]bool{"saved": true})
}

func (a *app) sendCode(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email string }
	if !jsonRead(w, r, &in) {
		return
	}
	_, _, _, peer, _ := a.snapshot()
	c := bridge.Client{Base: peer.Base}
	if err := c.Do(r.Context(), "POST", "accounts/code", map[string]string{"email": in.Email}, nil); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	send(w, 200, map[string]bool{"sent": true})
}
func (a *app) login(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email, Code, Name string }
	if !jsonRead(w, r, &in) {
		return
	}
	_, _, _, old, session := a.snapshot()
	reuse := ""
	if strings.EqualFold(in.Email, session.Email) {
		reuse = session.Device.ID
	}
	var connected bridge.Session
	c := bridge.Client{Base: old.Base}
	payload := map[string]string{"email": in.Email, "code": in.Code, "name": in.Name, "platform": "windows", "device_id": reuse}
	if err := c.Do(r.Context(), "POST", "accounts/verify", payload, &connected); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	if a.serverAddress() != old.Base {
		sendError(w, 409, "账号服务已变更，请重新登录")
		return
	}
	next.Server = old.Base
	next.Account = connected
	if connected.Device.ID != session.Device.ID {
		next.RemoteSender = ""
	}
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]string{"email": connected.Email})
}
func (a *app) logout(w http.ResponseWriter, r *http.Request) {
	_, _, _, c, _ := a.snapshot()
	_ = c.Do(r.Context(), "POST", "accounts/logout", nil, nil)
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	next.Account.Token = ""
	next.RemoteSender = ""
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	if a.remoteCancel != nil {
		a.remoteCancel()
	}
	send(w, 200, map[string]bool{"ok": true})
}
func (a *app) devices(w http.ResponseWriter, r *http.Request) {
	_, _, _, c, _ := a.snapshot()
	var items []bridge.Device
	if err := c.Do(r.Context(), "GET", "devices", nil, &items); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	send(w, 200, items)
}
func (a *app) tasks(w http.ResponseWriter, r *http.Request) {
	_, _, _, c, _ := a.snapshot()
	var items []bridge.Task
	if err := c.Do(r.Context(), "GET", "tasks", nil, &items); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	send(w, 200, items)
}
func (a *app) queue(w http.ResponseWriter, r *http.Request) {
	var in struct{ Target, Prompt string }
	if !jsonRead(w, r, &in) {
		return
	}
	_, _, _, c, _ := a.snapshot()
	var task bridge.Task
	if err := c.Do(r.Context(), "POST", "tasks", map[string]string{"target": in.Target, "prompt": in.Prompt}, &task); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	send(w, 200, task)
}
func (a *app) reject(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !jsonRead(w, r, &in) {
		return
	}
	_, _, _, c, _ := a.snapshot()
	var item bridge.Task
	if err := c.Do(r.Context(), "POST", "tasks/transition", bridge.Finish{ID: in.ID, Action: "reject"}, &item); err != nil {
		sendError(w, 400, err.Error())
		return
	}
	send(w, 200, item)
}
func (a *app) accept(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !jsonRead(w, r, &in) {
		return
	}
	if !a.lock(w) {
		return
	}
	defer func() { <-a.busy }()
	provider, conf, folder, c, _ := a.snapshot()
	if conf.Key == "" {
		sendError(w, 400, "在本机配置模型后才能执行")
		return
	}
	task, err := a.executeRemote(r.Context(), provider, conf, folder, c, in.ID, "")
	if err != nil {
		sendError(w, 502, err.Error())
		return
	}
	send(w, 200, task)
}
