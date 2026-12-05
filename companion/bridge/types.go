package bridge

import "strings"

const HistoryFormat = "andmore.conversation.v1"
const BodyLimit = 2 << 20

type Message struct {
	Role string `json:"role"`
	Text string `json:"text"`
}

type Conversation struct {
	Format   string    `json:"format"`
	Title    string    `json:"title"`
	Updated  int64     `json:"updated"`
	Messages []Message `json:"messages"`
}

func (c Conversation) Valid() bool {
	if c.Format != HistoryFormat || len([]rune(c.Title)) > 120 || len(c.Messages) == 0 || len(c.Messages) > 200 {
		return false
	}
	for _, m := range c.Messages {
		if (m.Role != "user" && m.Role != "assistant") || strings.TrimSpace(m.Text) == "" || len([]rune(m.Text)) > 8000 {
			return false
		}
	}
	return true
}

type Device struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Platform string `json:"platform"`
	SeenAt   int64  `json:"seen_at"`
}

type Session struct {
	Token  string `json:"token"`
	Email  string `json:"email"`
	Device Device `json:"device"`
}

type Task struct {
	ID      string `json:"id"`
	Source  string `json:"source"`
	Target  string `json:"target"`
	Prompt  string `json:"prompt"`
	Status  string `json:"status"`
	Result  string `json:"result"`
	Created int64  `json:"created"`
	Updated int64  `json:"updated"`
}

type Finish struct {
	ID     string `json:"id"`
	Action string `json:"action"`
	Result string `json:"result"`
}
