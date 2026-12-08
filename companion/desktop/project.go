package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"strings"
	"time"
	"unicode/utf8"
)

var projectTools = []map[string]any{
	{"name": "run_project_task", "description": "在用户选定的项目根目录后台执行固定任务，返回退出码和输出。支持 git_status、git_diff、go_test、go_build、npm_test、npm_build、dotnet_test、dotnet_build。", "parameters": schema("operation", "选择一项公开的项目任务")},
	{"name": "edit_project_file", "description": "用户要求修改代码时，读取确切文件后把唯一匹配的旧片段替换成新片段。old_text 为空只可创建不存在的文件。", "parameters": map[string]any{
		"type": "object", "required": []string{"path", "old_text", "new_text"}, "additionalProperties": false,
		"properties": map[string]any{
			"path":     map[string]string{"type": "string", "description": "项目内的相对路径"},
			"old_text": map[string]string{"type": "string", "description": "唯一匹配的完整旧片段。新文件用空字符串"},
			"new_text": map[string]string{"type": "string", "description": "替换后的文本"},
		},
	}},
}

type projectCommand struct {
	exe    string
	args   []string
	marker string
}

func projectOperation(name string) (projectCommand, bool) {
	git := []string{"--no-pager", "-c", "core.fsmonitor=false", "-c", "core.hooksPath=NUL"}
	switch name {
	case "git_status":
		return projectCommand{"git", append(git, "status", "--short"), ".git"}, true
	case "git_diff":
		return projectCommand{"git", append(git, "diff", "--no-ext-diff", "--no-textconv", "HEAD", "--"), ".git"}, true
	case "go_test":
		return projectCommand{"go", []string{"test", "-mod=readonly", "./..."}, "go.mod"}, true
	case "go_build":
		// 包模式只验证编译，不把二进制写到源码根目录。
		return projectCommand{"go", []string{"build", "-mod=readonly", "./..."}, "go.mod"}, true
	case "dotnet_test":
		return projectCommand{"dotnet", []string{"test", "--no-restore", "--nologo"}, "dotnet"}, true
	case "dotnet_build":
		return projectCommand{"dotnet", []string{"build", "--no-restore", "--nologo"}, "dotnet"}, true
	case "npm_test":
		return projectCommand{"node", []string{"test"}, "package.json"}, true
	case "npm_build":
		return projectCommand{"node", []string{"run", "build"}, "package.json"}, true
	}
	return projectCommand{}, false
}

type commandOutput struct {
	data      []byte
	truncated bool
}

func (o *commandOutput) Write(p []byte) (int, error) {
	n := min(len(p), (32<<10)-len(o.data))
	o.data = append(o.data, p[:n]...)
	o.truncated = o.truncated || n < len(p)
	return len(p), nil
}

func runProjectOperation(ctx context.Context, folder, raw string) map[string]any {
	var params struct{ Operation string }
	if json.Unmarshal([]byte(raw), &params) != nil {
		return map[string]any{"error": "项目任务参数无效"}
	}
	spec, ok := projectOperation(params.Operation)
	if !ok {
		return map[string]any{"error": "不支持这个项目任务，请使用已公布的操作"}
	}
	root, err := os.OpenRoot(folder)
	if err != nil {
		return map[string]any{"error": "项目目录不可访问"}
	}
	defer root.Close()
	if spec.marker == "dotnet" {
		dir, err := root.Open(".")
		if err != nil {
			return map[string]any{"error": "无法读取项目根目录"}
		}
		files, err := dir.ReadDir(500)
		dir.Close()
		found := false
		for _, file := range files {
			switch strings.ToLower(path.Ext(file.Name())) {
			case ".sln", ".slnx", ".csproj", ".fsproj", ".vbproj":
				info, err := root.Lstat(file.Name())
				found = found || (err == nil && info.Mode().IsRegular())
			}
		}
		if (err != nil && err != io.EOF) || !found {
			return map[string]any{"error": "请选择含有 .NET 解决方案或项目文件的目录"}
		}
	} else if info, err := root.Lstat(spec.marker); err != nil || (!info.Mode().IsRegular() && !(spec.marker == ".git" && info.IsDir())) {
		return map[string]any{"error": "请选择含有 " + spec.marker + " 的项目根目录"}
	}

	binary, err := exec.LookPath(spec.exe)
	if err != nil || !filepath.IsAbs(binary) {
		return map[string]any{"error": "未找到本机 " + spec.exe + "，请先安装并添加到 PATH"}
	}
	realBinary, err := filepath.EvalSymlinks(binary)
	if err != nil {
		return map[string]any{"error": "无法核实本机工具的安装路径"}
	}
	realFolder, err := filepath.EvalSymlinks(folder)
	if err != nil {
		return map[string]any{"error": "无法核实项目目录"}
	}
	if rel, err := filepath.Rel(realFolder, realBinary); err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return map[string]any{"error": "请使用工作目录外已安装的开发工具"}
	}
	args := spec.args
	if spec.exe == "node" {
		npm := filepath.Join(filepath.Dir(realBinary), "node_modules", "npm", "bin", "npm-cli.js")
		if info, err := os.Stat(npm); err != nil || !info.Mode().IsRegular() {
			return map[string]any{"error": "未找到随 Node.js 安装的 npm"}
		}
		args = append([]string{npm}, args...)
	}
	ctx, cancel := context.WithTimeout(ctx, 3*time.Minute)
	defer cancel()
	cmd := exec.CommandContext(ctx, realBinary, args...)
	cmd.Dir = realFolder
	cmd.WaitDelay = 2 * time.Second
	// 仅传递构建工具必需的环境，避免把进程中的账号和模型令牌交给项目。
	for _, key := range []string{"PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "USERPROFILE", "HOME", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "GOPATH", "GOCACHE", "GOMODCACHE", "DOTNET_ROOT", "PROGRAMFILES", "PROGRAMFILES(X86)", "USERDOMAIN", "USERNAME", "LANG"} {
		if value, ok := os.LookupEnv(key); ok {
			cmd.Env = append(cmd.Env, key+"="+value)
		}
	}
	cmd.Env = append(cmd.Env, "CI=true", "GIT_TERMINAL_PROMPT=0", "GCM_INTERACTIVE=Never", "GOPROXY=off", "GOSUMDB=off", "GOWORK=off", "GOTOOLCHAIN=local", "DOTNET_CLI_TELEMETRY_OPTOUT=1")
	var output commandOutput
	cmd.Stdout, cmd.Stderr = &output, &output
	err = runQuiet(cmd)
	result := map[string]any{"operation": params.Operation, "output": strings.ToValidUTF8(string(output.data), "�"), "truncated": output.truncated}
	switch {
	case ctx.Err() != nil:
		result["error"] = "项目任务已停止或超过执行时限"
	case err == nil:
		result["exit_code"] = 0
	default:
		var exit *exec.ExitError
		if errors.As(err, &exit) {
			result["exit_code"] = exit.ExitCode()
		} else {
			result["error"] = "无法启动或回收项目进程"
		}
	}
	return result
}

func editProjectFile(folder, raw string) map[string]any {
	fail := func(s string) map[string]any { return map[string]any{"error": s} }
	var p struct {
		Path string
		Old  *string `json:"old_text"`
		New  *string `json:"new_text"`
	}
	if json.Unmarshal([]byte(raw), &p) != nil || p.Old == nil || p.New == nil ||
		len(*p.Old)+len(*p.New) > 64<<10 || strings.ContainsRune(*p.Old, 0) || strings.ContainsRune(*p.New, 0) {
		return fail("请提供有效的原文和替换文本，合计不得超过 64 KiB")
	}
	rel := strings.ReplaceAll(p.Path, "\\", "/")
	if !fs.ValidPath(rel) || strings.Contains(rel, ":") {
		return fail("请提供项目内的相对路径")
	}
	for _, part := range strings.Split(strings.ToLower(rel), "/") {
		if strings.HasPrefix(part, ".") || strings.HasSuffix(part, ".") || strings.HasSuffix(part, " ") ||
			part == "node_modules" || part == "vendor" {
			return fail("请选择普通的项目源文件")
		}
	}
	switch strings.ToLower(path.Ext(rel)) {
	case ".go", ".kt", ".java", ".py", ".cs", ".fs", ".js", ".jsx", ".ts", ".tsx", ".html", ".css",
		".rs", ".c", ".h", ".cpp", ".hpp", ".md", ".txt", ".json", ".xml", ".yaml", ".yml", ".toml", ".properties":
	default:
		return fail("该文件格式不在可编辑的项目文本类型中")
	}
	root, err := os.OpenRoot(folder)
	if err != nil {
		return fail("项目目录不可访问")
	}
	defer root.Close()
	if *p.Old == "" {
		f, err := root.OpenFile(rel, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0644)
		if err != nil {
			return fail("文件已存在或父目录不可写")
		}
		_, writeErr := io.WriteString(f, *p.New)
		closeErr := f.Close()
		if writeErr != nil || closeErr != nil {
			_ = root.Remove(rel)
			return fail("新建文件失败")
		}
		return map[string]any{"path": rel, "created": true}
	}
	info, err := root.Lstat(rel)
	if err != nil || !info.Mode().IsRegular() || info.Size() > 2<<20 {
		return fail("文件不存在、不是普通文本或超过 2 MiB")
	}
	source, err := root.Open(rel)
	if err != nil {
		return fail("无法读取文件")
	}
	current, err := io.ReadAll(io.LimitReader(source, (2<<20)+1))
	source.Close()
	if err != nil || len(current) > 2<<20 || !utf8.Valid(current) || bytes.IndexByte(current, 0) >= 0 {
		return fail("仅支持不超过 2 MiB 的 UTF-8 文本")
	}
	if bytes.Count(current, []byte(*p.Old)) != 1 {
		return fail("原文必须恰好匹配一次，请重新读取目标片段")
	}
	next := bytes.Replace(current, []byte(*p.Old), []byte(*p.New), 1)
	temporary := path.Join(path.Dir(rel), ".andmore-edit-"+id())
	f, err := root.OpenFile(temporary, os.O_WRONLY|os.O_CREATE|os.O_EXCL, info.Mode().Perm())
	if err != nil {
		return fail("无法创建临时文件")
	}
	defer root.Remove(temporary)
	_, writeErr := f.Write(next)
	syncErr := f.Sync()
	closeErr := f.Close()
	if writeErr != nil || syncErr != nil || closeErr != nil {
		return fail("无法保存替换文字")
	}
	latest, err := root.Lstat(rel)
	if err != nil || !os.SameFile(info, latest) || latest.Size() != info.Size() || latest.ModTime() != info.ModTime() {
		return fail("文件已被其他程序改动，请重新读取")
	}
	if err := root.Rename(temporary, rel); err != nil {
		return fail("无法替换原文件，请检查是否被占用")
	}
	return map[string]any{"path": rel, "edited": true}
}
