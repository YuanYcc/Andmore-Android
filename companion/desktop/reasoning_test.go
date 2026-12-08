package main

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"testing"

	"andmore.local/companion/bridge"
)

func TestResponsesSendsNativeEffortAndToolOutput(t *testing.T) {
	folder := t.TempDir()
	if err := os.WriteFile(filepath.Join(folder, "test.txt"), []byte("verified"), 0600); err != nil {
		t.Fatal(err)
	}
	turn := 0
	model := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Reasoning map[string]string
			Input     []map[string]any
		}
		if r.URL.Path != "/v1/responses" || json.NewDecoder(r.Body).Decode(&body) != nil || body.Reasoning["effort"] != "max" {
			t.Error("the request did not carry Responses reasoning.effort=max")
			w.WriteHeader(400)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		turn++
		if turn == 1 {
			fmt.Fprintln(w, `data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"function_call","call_id":"read","name":"read_text_file","arguments":"{\"path\":\"test.txt\"}"}]}}`)
		} else {
			item := body.Input[len(body.Input)-1]
			var result map[string]any
			output, exists := item["output"].(string)
			if item["type"] != "function_call_output" || item["call_id"] != "read" || !exists ||
				json.Unmarshal([]byte(output), &result) != nil || result["contents"] != "verified" {
				t.Errorf("unexpected Responses tool output: %v", item)
			}
			fmt.Fprintln(w, `data: {"type":"response.output_text.delta","delta":"确认"}`)
			fmt.Fprintln(w, `data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message"}]}}`)
		}
	}))
	defer model.Close()
	p := profile{Base: model.URL + "/v1/responses", Key: "fixture", Model: "gpt-6.1-sol", Effort: "max"}
	got, _, err := ask(context.Background(), "compatible", p, []bridge.Message{{Role: "user", Text: "读文件"}}, workspaceAccess{path: folder}, func(streamEvent) error { return nil })
	if err != nil || got != "确认" || turn != 2 {
		t.Fatalf("got %q, %v, turns=%d", got, err, turn)
	}
}

func TestUltraRequiresProviderDeclaration(t *testing.T) {
	p := profile{Provider: "compatible", Model: "gpt-6.1-sol"}
	if slices.Contains(p.reasoningChoices(), "ultra") || !slices.Contains(p.reasoningChoices(), "xhigh") {
		t.Fatal("incorrect GPT-6.1 stock levels")
	}
	var metadata map[string]json.RawMessage
	_ = json.Unmarshal([]byte(`{"supported_reasoning_levels":[{"effort":"low"},"ultra","ultra","invalid"]}`), &metadata)
	p.DeclaredEfforts = declaredEfforts(metadata)
	if !slices.Equal(p.reasoningChoices(), []string{"", "low", "ultra"}) {
		t.Fatal(p.reasoningChoices())
	}
}
