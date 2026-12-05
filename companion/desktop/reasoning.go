package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"maps"
	"net/http"
	"net/url"
	"path"
	"slices"
	"strings"
	"time"
)

func reasoningModelID(model string) string {
	return snapshotSuffix.ReplaceAllString(strings.ToLower(path.Base(model)), "")
}

func (p profile) reasoningChoices() []string {
	name := reasoningModelID(p.Model)
	standard := []string{"low", "medium", "high"}
	if p.Provider == "gemini" {
		var levels []string
		switch name {
		case "gemini-2.5-pro", "gemini-3.1-pro-preview", "gemini-3.5-flash", "gemini-3.8-flash", "gemini-4-argon", "gemini-4-carbon":
			levels = standard
		case "gemini-2.5-flash", "gemini-2.5-flash-lite":
			levels = append([]string{"none"}, standard...)
		case "gemini-3-pro-preview":
			levels = []string{"low", "high"}
		case "gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.6-flash":
			levels = append([]string{"minimal"}, standard...)
		case "gemini-4-neon", "gemini-4-hydrogen":
			levels = append(standard, "xhigh")
		}
		return append([]string{""}, levels...)
	}
	if p.DeclaredEfforts != nil {
		return append([]string{""}, *p.DeclaredEfforts...)
	}
	var levels []string
	switch name {
	case "gpt-6.1-sol", "gpt-6.1-astra", "gpt-6.1-terra", "gpt-6.2-sol", "gpt-6.2-astra":
		levels = append(standard, "xhigh", "max")
	case "gpt-6-luna", "gpt-6-sol":
		levels = append([]string{"none"}, append(standard, "xhigh", "max")...)
	case "gpt-5.2-codex", "gpt-5.3-codex":
		levels = append(standard, "xhigh")
	case "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.5":
		levels = append([]string{"none"}, append(standard, "xhigh")...)
	case "gpt-5", "gpt-5-mini", "gpt-5-nano":
		levels = append([]string{"minimal"}, standard...)
	case "gpt-5.1":
		levels = append([]string{"none"}, standard...)
	case "o1", "o3", "o3-mini", "o4-mini":
		levels = standard
	}
	return append([]string{""}, levels...)
}

func useResponses(base *url.URL, model string) bool {
	if strings.HasSuffix(strings.TrimRight(base.Path, "/"), "/responses") {
		return true
	}
	if base.Hostname() != "api.openai.com" {
		return false
	}
	switch reasoningModelID(model) {
	case "gpt-6.1-sol", "gpt-6.1-astra", "gpt-6-luna", "gpt-5.2-codex", "gpt-5.3-codex":
		return true
	default:
		return false
	}
}

func declaredEfforts(model map[string]json.RawMessage) *[]string {
	for _, key := range []string{"supported_reasoning_levels", "supported_reasoning_efforts", "reasoning_efforts"} {
		var entries []json.RawMessage
		if raw := model[key]; len(raw) == 0 || json.Unmarshal(raw, &entries) != nil || entries == nil {
			continue
		}
		levels := []string{}
		for _, entry := range entries {
			var level string
			if json.Unmarshal(entry, &level) != nil {
				var item struct{ Effort string }
				_ = json.Unmarshal(entry, &item)
				level = item.Effort
			}
			level = strings.ToLower(strings.TrimSpace(level))
			if slices.Contains([]string{"none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra"}, level) &&
				!slices.Contains(levels, level) {
				levels = append(levels, level)
			}
		}
		return &levels
	}
	return nil
}

func fetchReasoningLevels(ctx context.Context, p profile) (*[]string, error) {
	base, err := modelURL(p.Base)
	if err != nil {
		return nil, err
	}
	base.Path = strings.TrimRight(base.Path, "/")
	base.Path = strings.TrimSuffix(strings.TrimSuffix(base.Path, "/chat/completions"), "/responses")
	ctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, "GET", base.JoinPath("models").String(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+p.Key)
	res, err := textClient.Do(req)
	if err != nil {
		return nil, errors.New("无法连接模型目录接口")
	}
	defer res.Body.Close()
	var catalog struct{ Data []map[string]json.RawMessage }
	if res.StatusCode != 200 || json.NewDecoder(io.LimitReader(res.Body, 2<<20)).Decode(&catalog) != nil {
		return nil, errors.New("模型目录读取失败，请检查地址、密钥和服务权限")
	}
	for _, model := range catalog.Data {
		var id string
		if json.Unmarshal(model["id"], &id) == nil && id == p.Model {
			return declaredEfforts(model), nil
		}
	}
	return nil, nil
}

func (a *app) readReasoningLevels(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !jsonRead(w, r, &in) {
		return
	}
	a.mu.Lock()
	p := a.data.Profiles[in.ID].normalized(in.ID)
	a.mu.Unlock()
	if p.Key == "" || p.Model == "" || p.Provider == "gemini" {
		sendError(w, 400, "请先保存此 API 配置和密钥")
		return
	}
	levels, err := fetchReasoningLevels(r.Context(), p)
	if err != nil {
		sendError(w, 502, err.Error())
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	current, ok := a.data.Profiles[in.ID]
	if !ok || current.Base != p.Base || current.Model != p.Model || current.Key != p.Key {
		sendError(w, 409, "模型配置已变化，请重试")
		return
	}
	current = current.normalized(in.ID)
	current.DeclaredEfforts = levels
	if !slices.Contains(current.reasoningChoices(), current.Effort) {
		current.Effort = ""
	}
	next := a.data
	next.Profiles = maps.Clone(a.data.Profiles)
	next.Profiles[in.ID] = current
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	send(w, 200, map[string]bool{"declared": levels != nil})
}
