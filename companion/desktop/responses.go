package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"strings"
)

// Responses 的工具调用和加密推理项目完整回传给模型，供下一轮继续执行。
func readResponses(scanner *bufio.Scanner, onText func(string) error) (modelRound, error) {
	var round modelRound
	var answer strings.Builder
	for scanner.Scan() {
		line, ok := strings.CutPrefix(scanner.Text(), "data:")
		if !ok || strings.TrimSpace(line) == "[DONE]" {
			continue
		}
		var event struct {
			Type, Delta string
			Response    struct {
				Status string
				Output []map[string]any
				Usage  struct {
					Input  int64 `json:"input_tokens"`
					Output int64 `json:"output_tokens"`
				}
			}
		}
		if json.Unmarshal([]byte(line), &event) != nil {
			return round, errors.New("模型 Responses 流格式无效")
		}
		switch event.Type {
		case "response.output_text.delta", "response.refusal.delta":
			answer.WriteString(event.Delta)
			if err := onText(event.Delta); err != nil {
				return round, err
			}
		case "response.failed", "response.incomplete", "error":
			return round, errors.New("模型未完成回复，请检查模型、权限和思考强度")
		case "response.completed":
			if event.Response.Status != "completed" {
				return round, errors.New("模型没有返回完整回复")
			}
			round.usage = usage{event.Response.Usage.Input, event.Response.Usage.Output}
			round.responseItems = event.Response.Output
			for _, item := range event.Response.Output {
				if answer.Len() == 0 && item["type"] == "message" {
					parts, _ := item["content"].([]any)
					for _, part := range parts {
						fields, _ := part.(map[string]any)
						delta, _ := fields["text"].(string)
						if delta == "" {
							delta, _ = fields["refusal"].(string)
						}
						if delta != "" {
							answer.WriteString(delta)
							if err := onText(delta); err != nil {
								return round, err
							}
						}
					}
				}
				if item["type"] != "function_call" {
					continue
				}
				id, _ := item["call_id"].(string)
				name, _ := item["name"].(string)
				args, _ := item["arguments"].(string)
				if id == "" || name == "" || len(args) > 65536 {
					return round, errors.New("模型返回无效的工具调用")
				}
				round.calls = append(round.calls, functionCall{id, name, args})
			}
			round.text = answer.String()
			return round, nil
		}
	}
	if err := scanner.Err(); err != nil {
		return round, err
	}
	return round, errors.New("模型 Responses 流式响应中断")
}
