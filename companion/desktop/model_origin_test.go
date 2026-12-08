package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestSameModelOrigin(t *testing.T) {
	for _, tc := range []struct {
		old, next string
		same      bool
	}{
		{"https://EXAMPLE.test/v1", "https://example.test:443/v2", true},
		{"https://example.test/v1", "https://example.test:444/v1", false},
		{"https://example.test/v1", "https://different.test/v1", false},
		{"http://localhost:1234/v1", "https://localhost:1234/v1", false},
	} {
		if sameModelOrigin(tc.old, tc.next) != tc.same {
			t.Errorf("unexpected origin comparison for %q and %q", tc.old, tc.next)
		}
	}
}

func TestProfileRejectsReusingCredentialOnNewOrigin(t *testing.T) {
	a := app{data: appData{Profiles: map[string]profile{
		"openai": {Name: "OpenAI", Provider: "openai", Base: "https://api.openai.com/v1", Model: "gpt-4o-mini", Key: "fixture"},
	}}}
	resp := httptest.NewRecorder()
	r := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(`{"ID":"openai","Name":"OpenAI","Provider":"openai","Base":"https://other.test/v1","Model":"gpt-4o-mini"}`))
	a.profile(resp, r)
	if resp.Code != http.StatusBadRequest || !strings.Contains(resp.Body.String(), "更换 API 服务器") || a.data.Profiles["openai"].Base != "https://api.openai.com/v1" {
		t.Fatalf("cross-origin edit was not safely rejected: %d", resp.Code)
	}
}
