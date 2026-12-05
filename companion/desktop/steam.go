package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

const steamStore = "https://store.steampowered.com"

var steamDetailTool = map[string]any{
	"name": "get_game_details", "description": "根据 Steam App ID 查询游戏详情和公开评价",
	"parameters": map[string]any{"type": "object", "properties": map[string]any{
		"app_id": map[string]any{"type": "integer", "description": "Steam 游戏商店 App ID"},
	}, "required": []string{"app_id"}, "additionalProperties": false},
}

func steamGet(ctx context.Context, address string, reviewPath string, output any) error {
	target, err := url.Parse(address)
	if err != nil {
		return err
	}
	client := &http.Client{Timeout: 18 * time.Second, CheckRedirect: func(next *http.Request, via []*http.Request) error {
		u := next.URL
		if reviewPath == "" || len(via) > 3 || u.Scheme != "https" || u.Host != target.Host ||
			u.User != nil || strings.TrimRight(u.EscapedPath(), "/") != reviewPath {
			return http.ErrUseLastResponse
		}
		return nil
	}}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, target.String(), nil)
	if err != nil {
		return err
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		if location, err := resp.Location(); err == nil {
			return fmt.Errorf("Steam HTTP %d，跳转目标路径 %s", resp.StatusCode, location.EscapedPath())
		}
		return fmt.Errorf("Steam HTTP %d", resp.StatusCode)
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(output); err != nil {
		return fmt.Errorf("Steam 返回的并非有效 JSON：%w", err)
	}
	return nil
}

func steamGameDetails(ctx context.Context, arguments string) map[string]any {
	var args struct {
		AppID int `json:"app_id"`
	}
	if json.Unmarshal([]byte(arguments), &args) != nil || args.AppID <= 0 {
		return map[string]any{"error": "请提供有效的 Steam App ID"}
	}
	id := strconv.Itoa(args.AppID)
	data := map[string]struct {
		Success bool `json:"success"`
		Data    struct {
			Name        string `json:"name"`
			Description string `json:"short_description"`
			Price       struct {
				Final string `json:"final_formatted"`
			} `json:"price_overview"`
		} `json:"data"`
	}{}
	if err := steamGet(ctx, steamStore+"/api/appdetails?appids="+id+"&cc=hk&l=schinese", "", &data); err != nil {
		return map[string]any{"error": err.Error()}
	}
	game := data[id]
	if !game.Success || game.Data.Name == "" {
		return map[string]any{"error": "Steam 未提供该游戏详情，可能存在地区限制"}
	}
	result := map[string]any{"title": game.Data.Name, "url": steamStore + "/app/" + id + "/", "app_id": args.AppID,
		"description": game.Data.Description, "region": "HK", "source": "Steam 商店"}
	if game.Data.Price.Final != "" {
		result["price"] = game.Data.Price.Final
	}
	route := "/appreviews/" + id
	var reviews struct {
		Success int `json:"success"`
		Summary *struct {
			Count    int64 `json:"total_reviews"`
			Positive int64 `json:"total_positive"`
		} `json:"query_summary"`
	}
	reviewURL := steamStore + route + "?json=1&num_per_page=1&language=all&purchase_type=all&filter=all"
	directErr := steamGet(ctx, reviewURL, route, &reviews)
	if directErr == nil && reviews.Success == 1 && reviews.Summary != nil &&
		reviews.Summary.Positive >= 0 && reviews.Summary.Positive <= reviews.Summary.Count {
		result["review_source"] = reviewURL
		if reviews.Summary.Count > 0 {
			result["reviews"] = reviews.Summary.Count
			result["positive_percent"] = reviews.Summary.Positive * 100 / reviews.Summary.Count
		}
		return result
	}
	if directErr == nil {
		directErr = fmt.Errorf("Steam 未返回公开评价汇总")
	}
	log.Printf("Steam 评价 appid=%s: %v", id, directErr)
	histogramPath := "/appreviewhistogram/" + id
	histogramURL := steamStore + histogramPath + "?l=english"
	var histogram struct {
		Success int `json:"success"`
		Results struct {
			Rollups []struct {
				Positive *int64 `json:"recommendations_up"`
				Negative *int64 `json:"recommendations_down"`
			} `json:"rollups"`
		} `json:"results"`
	}
	err := steamGet(ctx, histogramURL, histogramPath, &histogram)
	if err == nil && histogram.Success == 1 && len(histogram.Results.Rollups) > 0 {
		var up, down int64
		for _, bucket := range histogram.Results.Rollups {
			if bucket.Positive == nil || bucket.Negative == nil || *bucket.Positive < 0 || *bucket.Negative < 0 {
				err = fmt.Errorf("Steam 评价统计字段缺失")
				break
			}
			up += *bucket.Positive
			down += *bucket.Negative
		}
		if err == nil {
			result["review_source"] = histogramURL
			result["review_scope"] = "Steam 公开评价趋势累计值，统计口径可能与商店汇总不同"
			if total := up + down; total > 0 {
				result["reviews"] = total
				result["positive_percent"] = up * 100 / total
			}
			return result
		}
	}
	if err == nil {
		err = fmt.Errorf("Steam 未返回公开评价趋势")
	}
	log.Printf("Steam 评价趋势 appid=%s: %v", id, err)
	result["review_error"] = fmt.Sprintf("%v；备用趋势：%v", directErr, err)
	return result
}
