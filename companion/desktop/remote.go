package main

import (
	"context"
	"errors"
	"net/http"
	"regexp"
	"strings"
	"time"

	"andmore.local/companion/bridge"
)

var deviceID = regexp.MustCompile(`^[a-f0-9]{32}$`)

func (a *app) remoteSettings(w http.ResponseWriter, r *http.Request) {
	var in struct{ Sender string }
	if !jsonRead(w, r, &in) {
		return
	}
	_, _, folder, c, session := a.snapshot()
	if in.Sender != "" {
		if !folder.projectTasks || session.Token == "" || !deviceID.MatchString(in.Sender) || in.Sender == session.Device.ID {
			sendError(w, 400, "请先配置项目目录并登录，然后选择同一账号下的另一台设备")
			return
		}
		var devices []bridge.Device
		if err := c.Do(r.Context(), "GET", "devices", nil, &devices); err != nil {
			sendError(w, 502, err.Error())
			return
		}
		found := false
		for _, device := range devices {
			found = found || device.ID == in.Sender
		}
		if !found {
			sendError(w, 400, "这台设备已不在当前账号的设备列表中")
			return
		}
	}

	a.mu.Lock()
	defer a.mu.Unlock()
	if in.Sender != "" && (session.Token != a.data.Account.Token || folder.path != a.data.Workspace || !a.data.ProjectTasks) {
		sendError(w, 409, "本机授权设置已变化，请重新选择")
		return
	}
	previous := a.data.RemoteSender
	next := a.data
	next.RemoteSender = in.Sender
	if err := a.commit(next); err != nil {
		sendError(w, 500, err.Error())
		return
	}
	if previous != in.Sender && a.remoteCancel != nil {
		a.remoteCancel()
	}
	send(w, 200, map[string]bool{"saved": true})
}

func (a *app) watchRemote(ctx context.Context) {
	ticker := time.NewTicker(10 * time.Second)
	defer ticker.Stop()
	for {
		a.pollRemote(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func (a *app) pollRemote(ctx context.Context) {
	provider, config, folder, client, session := a.snapshot()
	a.mu.Lock()
	sender := a.data.RemoteSender
	a.mu.Unlock()
	if sender == "" || session.Token == "" || !folder.projectTasks || config.Key == "" {
		return
	}
	var tasks []bridge.Task
	if err := client.Do(ctx, "GET", "tasks", nil, &tasks); err != nil {
		return
	}
	// 中继按更新时间倒序返回，先执行最早的待办任务。
	for i := len(tasks) - 1; i >= 0; i-- {
		task := tasks[i]
		if task.Status != "pending" || task.Source != sender || task.Target != session.Device.ID {
			continue
		}
		select {
		case a.busy <- struct{}{}:
			defer func() { <-a.busy }()
			_, _ = a.executeRemote(ctx, provider, config, folder, client, task.ID, sender)
		default:
		}
		return
	}
}

func (a *app) executeRemote(ctx context.Context, provider string, conf profile, folder workspaceAccess,
	client bridge.Client, taskID, automaticSender string) (bridge.Task, error) {
	var task bridge.Task
	if !deviceID.MatchString(taskID) {
		return task, errors.New("任务编号无效")
	}
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	a.mu.Lock()
	valid := client.Token != "" && client.Token == a.data.Account.Token && client.Base == a.serverAddress() &&
		a.data.Workspace == folder.path && folder.projectTasks == a.data.ProjectTasks
	valid = valid && (automaticSender == "" || folder.projectTasks && automaticSender == a.data.RemoteSender)
	if !valid {
		a.mu.Unlock()
		return task, errors.New("接收端授权已变化")
	}
	target := a.data.Account.Device.ID
	a.remoteCancel = cancel
	a.mu.Unlock()
	defer func() {
		a.mu.Lock()
		a.remoteCancel = nil
		a.mu.Unlock()
	}()

	if err := client.Do(ctx, "POST", "tasks/transition", bridge.Finish{ID: taskID, Action: "accept"}, &task); err != nil {
		return task, err
	}

	prompt := task.Prompt
	messages := []bridge.Message{{Role: "user", Text: prompt}}
	var logs []toolReceipt
	finish := bridge.Finish{ID: taskID, Action: "done"}
	if task.ID != taskID || task.Target != target || task.Status != "running" || (automaticSender != "" && task.Source != automaticSender) {
		finish.Action, finish.Result = "failed", "任务来源和接收端授权不匹配"
	} else {
		answer, _, err := ask(ctx, provider, conf, messages, folder, func(event streamEvent) error {
			if event.Tool != nil && len(logs) < 32 {
				logs = append(logs, *event.Tool)
			}
			return nil
		})
		finish.Result = bound(strings.TrimSpace(answer), 4000)
		if err != nil {
			finish.Action = "failed"
			if ctx.Err() != nil {
				finish.Result = "任务已在 Windows 接收端停止"
			} else {
				finish.Result = bound(err.Error(), 4000)
			}
		}
	}
	messages = append(messages, bridge.Message{Role: "assistant", Text: finish.Result})
	saveErr := a.saveRecord(record{ID: "remote-" + taskID, Conversation: bridge.Conversation{
		Format: bridge.HistoryFormat, Title: "远程 · " + bound(prompt, 48), Messages: messages, Updated: time.Now().UnixMilli(),
	}, Tools: map[int][]toolReceipt{1: logs}})

	status, stop := context.WithTimeout(context.Background(), 12*time.Second)
	defer stop()
	if err := client.Do(status, "POST", "tasks/transition", finish, &task); err != nil {
		return task, err
	}
	return task, saveErr
}
