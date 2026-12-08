package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"errors"
	"image"
	"image/jpeg"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func testAppearancePicture(t *testing.T, width, height int) string {
	t.Helper()
	var imageBytes bytes.Buffer
	if err := jpeg.Encode(&imageBytes, image.NewRGBA(image.Rect(0, 0, width, height)), nil); err != nil {
		t.Fatal(err)
	}
	return wallpaperPrefix + base64.StdEncoding.EncodeToString(imageBytes.Bytes())
}

func TestAppearanceCommitAndReload(t *testing.T) {
	const host = "127.0.0.1:17388"
	const key = "test-only-appearance-session"
	var persisted []byte
	a := &app{data: initData(), key: key, save: func(data appData) error {
		var err error
		persisted, err = json.Marshal(data)
		return err
	}}
	expected := defaultAppearance()
	call := func(application *app, method string, settings appearanceSettings, authorization string) *httptest.ResponseRecorder {
		t.Helper()
		payload, err := json.Marshal(settings)
		if err != nil {
			t.Fatal(err)
		}
		req := httptest.NewRequest(method, "http://"+host+"/local/appearance", bytes.NewReader(payload))
		req.Header.Set("X-Andmore-Session", authorization)
		rec := httptest.NewRecorder()
		application.handler(host).ServeHTTP(rec, req)
		return rec
	}
	check := func(rec *httptest.ResponseRecorder, want appearanceSettings) {
		t.Helper()
		var got appearanceSettings
		if rec.Code != http.StatusOK || json.Unmarshal(rec.Body.Bytes(), &got) != nil || got != want {
			t.Errorf("response code=%d, appearance fields differ", rec.Code)
		}
	}
	check(call(a, http.MethodGet, expected, key), expected)
	expected.Mode, expected.Preset, expected.Material = "dark", "lilac", "minimal"
	expected.Picture = testAppearancePicture(t, 12, 12)
	expected.Accent, expected.Background = "#5F83D0", "#223344"
	expected.Font, expected.Radius, expected.Blur, expected.Glass = 20, 0, 0, 40
	expected.Animations, expected.Animation, expected.Density = false, 0, "roomy"

	if denied := call(a, http.MethodPut, expected, "wrong"); denied.Code != http.StatusForbidden || persisted != nil {
		t.Fatal("an unauthorized request changed local appearance storage")
	}
	check(call(a, http.MethodPut, expected, key), expected)
	reloaded := initData()
	if err := json.Unmarshal(persisted, &reloaded); err != nil {
		t.Fatal(err)
	}
	if reloaded.Active != a.data.Active || len(reloaded.Profiles) != len(a.data.Profiles) ||
		len(reloaded.History) != len(a.data.History) {
		t.Fatal("appearance should preserve existing app data")
	}
	b := &app{data: reloaded, key: key, save: func(appData) error { return errors.New("fixture write failure") }}
	check(call(b, http.MethodGet, appearanceSettings{}, key), expected)
	failed := call(b, http.MethodPut, defaultAppearance(), key)
	if failed.Code != http.StatusInternalServerError {
		t.Fatalf("write error not reported: %d", failed.Code)
	}
	check(call(b, http.MethodGet, appearanceSettings{}, key), expected)
	check(call(a, http.MethodPut, defaultAppearance(), key), defaultAppearance())
}

func TestAppearanceRejectsInvalidOverrides(t *testing.T) {
	cases := map[string]func(*appearanceSettings){
		"external picture": func(s *appearanceSettings) { s.Picture = "https://example.com/image.jpeg" },
		"non-image base64": func(s *appearanceSettings) { s.Picture = wallpaperPrefix + "AAAA" },
		"oversize image":   func(s *appearanceSettings) { s.Picture = testAppearancePicture(t, 1441, 1) },
		"oversize input":   func(s *appearanceSettings) { s.Picture = wallpaperPrefix + strings.Repeat("a", 700<<10) },
		"invalid accent":   func(s *appearanceSettings) { s.Accent = "#abc" },
		"invalid color":    func(s *appearanceSettings) { s.Background = "not a color" },
		"invalid radius":   func(s *appearanceSettings) { s.Radius = -1 },
		"invalid density":  func(s *appearanceSettings) { s.Density = "anything" },
	}
	for name, edit := range cases {
		t.Run(name, func(t *testing.T) {
			a := defaultAppearance()
			edit(&a)
			if a.valid() {
				t.Fatal("appearance accepted an unsupported value")
			}
		})
	}
}
