package main

import (
	"bytes"
	"encoding/base64"
	"image/jpeg"
	"net/http"
	"regexp"
	"slices"
	"strings"
)

const maxWallpaperBytes = 448 << 10
const wallpaperPrefix = "data:image/jpeg;base64,"

var appearanceColor = regexp.MustCompile(`^#[0-9A-Fa-f]{6}$`)
var wallpaperBase64 = regexp.MustCompile(`^[A-Za-z0-9+/]+={0,2}$`)

type appearanceSettings struct {
	Mode       string `json:"mode"`
	Material   string `json:"material"`
	Preset     string `json:"preset"`
	Accent     string `json:"accent"`
	Background string `json:"background"`
	Picture    string `json:"picture"`
	Glass      int    `json:"glass"`
	Blur       int    `json:"blur"`
	Radius     int    `json:"radius"`
	Font       int    `json:"font"`
	Density    string `json:"density"`
	Animations bool   `json:"animations"`
	Animation  int    `json:"animation"`
}

func defaultAppearance() appearanceSettings {
	return appearanceSettings{
		Mode: "system", Material: "glass", Preset: "ice", Glass: 80, Blur: 18,
		Radius: 12, Font: 15, Density: "balanced", Animations: true, Animation: 85,
	}
}

func (s appearanceSettings) valid() bool {
	if !slices.Contains([]string{"system", "light", "dark"}, s.Mode) ||
		!slices.Contains([]string{"glass", "minimal", "solid"}, s.Material) ||
		!slices.Contains([]string{"ice", "mint", "lilac", "silver"}, s.Preset) ||
		!slices.Contains([]string{"compact", "balanced", "roomy"}, s.Density) ||
		(s.Accent != "" && !appearanceColor.MatchString(s.Accent)) ||
		(s.Background != "" && !appearanceColor.MatchString(s.Background)) ||
		s.Glass < 40 || s.Glass > 100 || s.Blur < 0 || s.Blur > 28 ||
		s.Radius < 0 || s.Radius > 24 || s.Font < 13 || s.Font > 20 ||
		s.Animation < 0 || s.Animation > 125 {
		return false
	}
	if s.Picture == "" {
		return true
	}
	if len(s.Picture) > len(wallpaperPrefix)+base64.StdEncoding.EncodedLen(maxWallpaperBytes) ||
		!strings.HasPrefix(s.Picture, wallpaperPrefix) {
		return false
	}
	data := strings.TrimPrefix(s.Picture, wallpaperPrefix)
	if !wallpaperBase64.MatchString(data) {
		return false
	}
	picture, err := base64.StdEncoding.Strict().DecodeString(data)
	if err != nil || len(picture) > maxWallpaperBytes {
		return false
	}
	config, err := jpeg.DecodeConfig(bytes.NewReader(picture))
	return err == nil && config.Width > 0 && config.Height > 0 && config.Width <= 1440 && config.Height <= 1440
}

// Keep appearance in the existing local DPAPI store. Browser storage is tied to
// the randomly assigned loopback port and would lose preferences on restart.
func (a *app) appearance(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodGet {
		a.mu.Lock()
		saved := a.data.Appearance
		a.mu.Unlock()
		if saved == nil {
			send(w, http.StatusOK, defaultAppearance())
		} else {
			send(w, http.StatusOK, *saved)
		}
		return
	}
	var nextAppearance appearanceSettings
	const limit = 640 << 10
	if !jsonReadLimit(w, r, &nextAppearance, limit) {
		return
	}
	if !nextAppearance.valid() {
		sendError(w, http.StatusBadRequest, "外观设置或背景图片不受支持")
		return
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	next := a.data
	next.Appearance = &nextAppearance
	if err := a.commit(next); err != nil {
		sendError(w, http.StatusInternalServerError, err.Error())
		return
	}
	send(w, http.StatusOK, nextAppearance)
}
