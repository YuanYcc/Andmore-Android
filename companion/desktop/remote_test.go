package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"andmore.local/companion/bridge"
)

func TestRemoteProjectUsesOnlyPairedSender(t *testing.T) {
	paired := strings.Repeat("a", 32)
	other := strings.Repeat("b", 32)
	target := strings.Repeat("c", 32)
	selectedTask := strings.Repeat("d", 32)
	folder := t.TempDir()
	source := filepath.Join(folder, "main.go")
	if err := os.WriteFile(source, []byte("package main\nconst count = 1\n"), 0600); err != nil {
		t.Fatal(err)
	}
	task := bridge.Task{ID: selectedTask, Source: paired, Target: target, Prompt: "将 main.go 里的 count 改为 2", Status: "pending"}
	unpairedTask := bridge.Task{ID: strings.Repeat("e", 32), Source: other, Target: target, Prompt: "不应执行", Status: "pending"}
	var calls []string
	var rounds int
	local := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		switch req.URL.Path {
		case "/api/v1/tasks":
			if req.Header.Get("Authorization") != "Bearer relay-test" {
				t.Error("relay token missing")
			}
			send(w, 200, []bridge.Task{task, unpairedTask})
		case "/api/v1/tasks/transition":
			var change bridge.Finish
			if err := json.NewDecoder(req.Body).Decode(&change); err != nil || change.ID != selectedTask {
				t.Errorf("unexpected transition: %v (%v)", change, err)
				sendError(w, 400, "unexpected transition")
				return
			}
			calls = append(calls, change.Action)
			if change.Action == "accept" {
				task.Status = "running"
			} else {
				task.Status, task.Result = change.Action, change.Result
			}
			send(w, 200, task)
		case "/v1/chat/completions":
			rounds++
			w.Header().Set("Content-Type", "text/event-stream")
			if rounds == 1 {
				fmt.Fprintln(w, `data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"edit","function":{"name":"edit_project_file","arguments":"{\"path\":\"main.go\",\"old_text\":\"count = 1\",\"new_text\":\"count = 2\"}"}}]},"finish_reason":"tool_calls"}]}`)
			} else {
				fmt.Fprintln(w, `data: {"choices":[{"delta":{"content":"已更新 count"},"finish_reason":"stop"}]}`)
			}
			fmt.Fprintln(w, "data: [DONE]")
		default:
			http.NotFound(w, req)
		}
	}))
	defer local.Close()
	state := initData()
	state.Server, state.Workspace, state.ProjectTasks, state.RemoteSender = local.URL, folder, true, paired
	state.Account = bridge.Session{Token: "relay-test", Device: bridge.Device{ID: target}}
	state.Profiles[state.Active] = profile{Base: local.URL + "/v1", Key: "test", Model: "test"}
	a := &app{data: state, save: func(appData) error { return nil }, busy: make(chan struct{}, 1)}
	a.pollRemote(context.Background())
	a.pollRemote(context.Background())
	got, err := os.ReadFile(source)
	if err != nil || string(got) != "package main\nconst count = 2\n" {
		t.Fatalf("source edit: %q, %v", got, err)
	}
	if strings.Join(calls, ",") != "accept,done" || rounds != 2 || task.Result != "已更新 count" ||
		len(a.data.History) != 1 || len(a.data.History[0].Tools[1]) != 1 || a.data.History[0].Tools[1][0].Error != "" {
		t.Fatalf("remote result or receipt missing: %v %d %v", calls, rounds, a.data.History)
	}
}

func TestProjectRejectsUnlistedCommandsAndOutOfScopeEdits(t *testing.T) {
	folder := t.TempDir()
	if result := runProjectOperation(context.Background(), folder, `{"operation":"git status && unexpected"}`); result["error"] == nil {
		t.Fatal("unlisted command was accepted")
	}
	for _, target := range []string{"../outside.go", ".git/config", ".env.json", "example.go:stream"} {
		raw, _ := json.Marshal(map[string]string{"path": target, "old_text": "", "new_text": "test"})
		if result := editProjectFile(folder, string(raw)); result["error"] == nil {
			t.Fatalf("unexpected edit to %v", target)
		}
	}
}
