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

func TestReadLargeUtf8InPages(t *testing.T) {
	folder := t.TempDir()
	content := strings.Repeat("a", 1024*1024-1) + strings.Repeat("中文🙂", 16000) + "结束"
	if err := os.WriteFile(filepath.Join(folder, "large.txt"), []byte(content), 0600); err != nil {
		t.Fatal(err)
	}
	whole := folderAction(context.Background(), folder, "read_text_file", `{"path":"large.txt"}`, effectiveTextReadMiB(0)<<20)
	if whole["eof"] != true || whole["contents"] != content {
		t.Fatal("default limit did not return whole file")
	}
	var offset int64
	var text strings.Builder
	for i := 0; i < 10; i++ {
		result := folderAction(context.Background(), folder, "read_text_file", fmt.Sprintf(`{"path":"large.txt","offset":%d}`, offset), 1<<20)
		if result["error"] != nil {
			t.Fatal(result["error"])
		}
		text.WriteString(result["contents"].(string))
		if result["eof"] == true {
			break
		}
		offset = result["next_offset"].(int64)
	}
	if offset != 1024*1024-1 || text.String() != content {
		t.Fatal("file pages did not reconstruct the original text")
	}
}

func TestWindowBackendStreamAndFileTool(t *testing.T) {
	folder := t.TempDir()
	file := strings.Repeat("// 本机工具读取成功\n", 50000) + "结束"
	if err := os.WriteFile(filepath.Join(folder, "demo.txt"), []byte(file), 0600); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		model                       string
		promptTokens, expectedBytes int
	}{
		{"gpt-6.2-sol", 10, len(file)},
		{"gpt-4o", 90000, 18910},
	} {
		t.Run(tc.model, func(t *testing.T) {
			checkFileToolRequest(t, folder, file, tc.model, tc.promptTokens, tc.expectedBytes)
		})
	}
	a := &app{data: initData(), key: "local-secret", save: func(appData) error { return nil }, busy: make(chan struct{}, 1)}
	req := httptest.NewRequest("GET", "http://127.0.0.1:12345/local/state", nil)
	rec := httptest.NewRecorder()
	a.handler(req.Host).ServeHTTP(rec, req)
	if rec.Code != 403 {
		t.Fatalf("expected desktop authorization, got %d", rec.Code)
	}
}

func checkFileToolRequest(t *testing.T, folder, file, modelName string, promptTokens, expectedBytes int) {
	t.Helper()
	var turn int
	model := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/chat/completions" || r.Header.Get("Authorization") != "Bearer test-fixture" {
			t.Errorf("bad model request: %s", r.URL)
			w.WriteHeader(400)
			return
		}
		var payload struct{ Messages []map[string]any }
		if err := json.NewDecoder(r.Body).Decode(&payload); err != nil {
			t.Error(err)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		turn++
		if turn == 1 {
			fmt.Fprintf(w, `data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"read","function":{"name":"read_text_file","arguments":"{\"path\":\"demo.txt\"}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":%d,"completion_tokens":100}}`+"\n", promptTokens)
		} else {
			last := payload.Messages[len(payload.Messages)-1]
			var returned struct {
				Contents, Path string
				EOF            bool
				NextOffset     int `json:"next_offset"`
			}
			body, _ := last["content"].(string)
			err := json.Unmarshal([]byte(body), &returned)
			size := len(returned.Contents)
			wantEOF := expectedBytes == len(file)
			if last["role"] != "tool" || err != nil || returned.Path != "demo.txt" || returned.EOF != wantEOF ||
				size > expectedBytes || size < expectedBytes-3 || !strings.HasPrefix(file, returned.Contents) ||
				(wantEOF && size != len(file)) || (!wantEOF && returned.NextOffset != size) {
				t.Errorf("wrong tool result: role %v, path %q, bytes %d, EOF %v", last["role"], returned.Path, len(returned.Contents), returned.EOF)
			}
			fmt.Fprintln(w, `data: {"choices":[{"delta":{"content":"已读取文件"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":3}}`)
		}
		fmt.Fprintln(w, "data: [DONE]")
	}))
	defer model.Close()
	config := workspaceAccess{path: folder}
	text, tokens, err := ask(context.Background(), "compatible", profile{Base: model.URL + "/v1", Key: "test-fixture", Model: modelName}, []bridge.Message{{Role: "user", Text: "读取 demo.txt"}}, config, func(streamEvent) error { return nil })
	if err != nil || turn != 2 || text != "已读取文件" || tokens.out != 103 {
		t.Fatalf("reply: %v %q %+v", err, text, tokens)
	}
	if res := folderAction(context.Background(), folder, "read_text_file", `{"path":"../outside.txt"}`, effectiveTextReadMiB(0)<<20); res["error"] == nil {
		t.Fatal("path escaped")
	}
}
