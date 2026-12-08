package bridge

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/url"
	"time"
)

type Client struct {
	Base  string
	Token string
}

func endpoint(base string) (*url.URL, error) {
	u, err := url.Parse(base)
	if err != nil || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.Fragment != "" {
		return nil, errors.New("请输入有效的服务地址")
	}
	local := u.Hostname() == "127.0.0.1" || u.Hostname() == "localhost" || u.Hostname() == "::1"
	if u.Scheme != "https" && !(local && u.Scheme == "http") {
		return nil, errors.New("服务器地址应使用 HTTPS")
	}
	return u, nil
}

func (c Client) Do(ctx context.Context, method, route string, input, output any) error {
	u, err := endpoint(c.Base)
	if err != nil {
		return err
	}
	var body io.Reader
	if input != nil {
		b, err := json.Marshal(input)
		if err != nil {
			return err
		}
		body = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, u.JoinPath("api", "v1", route).String(), body)
	if err != nil {
		return err
	}
	if c.Token != "" {
		req.Header.Set("Authorization", "Bearer "+c.Token)
	}
	if input != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	res, err := client.Do(req)
	if err != nil {
		return errors.New("无法连接 Andmore 服务器")
	}
	defer res.Body.Close()
	r := json.NewDecoder(io.LimitReader(res.Body, BodyLimit))
	if res.StatusCode != 200 {
		var status struct {
			Error string `json:"error"`
		}
		if r.Decode(&status) == nil && status.Error != "" {
			return errors.New(status.Error)
		}
		return errors.New("Andmore 服务器返回 " + res.Status)
	}
	if output == nil {
		return nil
	}
	return r.Decode(output)
}

var client = &http.Client{
	Timeout:       15 * time.Second,
	CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
}
