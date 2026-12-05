package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestStopKeepsPartialReplyAndUsesItOnGuidance(t *testing.T) {
	partial := strings.Repeat("正文", 4500)
	model := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var input struct {
			Messages []struct{ Role, Content string }
		}
		if err := json.NewDecoder(r.Body).Decode(&input); err != nil {
			t.Error(err)
			return
		}
		last := input.Messages[len(input.Messages)-1].Content
		w.Header().Set("Content-Type", "text/event-stream")
		if strings.HasPrefix(last, "继续") {
			if len(input.Messages) < 4 || input.Messages[len(input.Messages)-2].Content != partial || !strings.Contains(last, "attachment-marker") {
				t.Error("guidance omitted the saved reply or the attachment")
			}
			fmt.Fprintln(w, `data: {"choices":[{"delta":{"content":"收到引导"},"finish_reason":"stop"}]}`)
			fmt.Fprintln(w, "data: [DONE]")
			return
		}
		chunk, _ := json.Marshal(partial)
		fmt.Fprintf(w, "data: {\"choices\":[{\"delta\":{\"content\":%s}}]}\n", chunk)
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	}))
	defer model.Close()
	data := initData()
	data.Active = "compatible"
	data.Profiles["compatible"] = profile{Provider: "compatible", Key: "fixture", Model: "fixture", Base: model.URL + "/v1"}
	a := &app{data: data, save: func(appData) error { return nil }, busy: make(chan struct{}, 1)}
	mux := http.NewServeMux()
	a.api(mux)
	appServer := httptest.NewServer(mux)
	defer appServer.Close()
	client := &http.Client{Timeout: 5 * time.Second}
	call := func(route, body string) *http.Response {
		t.Helper()
		out, err := client.Post(appServer.URL+route, "application/json", strings.NewReader(body))
		if err != nil {
			t.Fatal(err)
		}
		if out.StatusCode != 200 {
			out.Body.Close()
			t.Fatalf("unexpected status %d", out.StatusCode)
		}
		return out
	}
	first := call("/local/chat", `{"text":"写一篇文章"}`)
	defer first.Body.Close()
	scanner := bufio.NewScanner(first.Body)
	var begin streamEvent
	if !scanner.Scan() || json.Unmarshal(scanner.Bytes(), &begin) != nil || begin.Type != "begin" {
		t.Fatal("no begin event")
	}
	var chunk streamEvent
	if !scanner.Scan() || json.Unmarshal(scanner.Bytes(), &chunk) != nil || chunk.Text != partial {
		t.Fatal("no partial response")
	}
	stop := call("/local/chat/stop", fmt.Sprintf(`{"id":%q}`, begin.RunID))
	stop.Body.Close()
	var finished streamEvent
	if !scanner.Scan() || json.Unmarshal(scanner.Bytes(), &finished) != nil || finished.Type != "stopped" {
		t.Fatal("no saved stop event")
	}
	a.mu.Lock()
	found := a.data.History[0]
	a.mu.Unlock()
	if !found.Stopped[1] || found.Messages[1].Text != partial {
		t.Fatal("partial reply was lost")
	}

	guidance := call("/local/chat", fmt.Sprintf(`{"id":%q,"text":"继续","documents":[{"name":"plan.txt","text":"attachment-marker"}]}`, begin.ID))
	defer guidance.Body.Close()
	var done bool
	next := bufio.NewScanner(guidance.Body)
	for next.Scan() {
		var event streamEvent
		if json.Unmarshal(next.Bytes(), &event) == nil && event.Type == "done" {
			done = true
		}
	}
	if !done {
		t.Fatal("guidance did not complete")
	}
	a.mu.Lock()
	final := a.data.History[0]
	a.mu.Unlock()
	if strings.Contains(final.Messages[2].Text, "attachment-marker") || len(final.Attachments[2]) != 1 {
		t.Fatal("attachment content was saved in the user turn or its name was lost")
	}
}
