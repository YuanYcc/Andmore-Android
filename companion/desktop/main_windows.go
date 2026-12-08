//go:build windows

package main

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"runtime"
	"syscall"
	"time"
	"unsafe"

	webview "github.com/jchv/go-webview2"
	"golang.org/x/sys/windows"
)

var shellExecute = windows.NewLazySystemDLL("shell32.dll").NewProc("ShellExecuteW")
var messageBox = windows.NewLazySystemDLL("user32.dll").NewProc("MessageBoxW")

func utf(v string) uintptr { p, _ := windows.UTF16PtrFromString(v); return uintptr(unsafe.Pointer(p)) }
func warning(text string)  { messageBox.Call(0, utf(text), utf("Andmore AI"), 0x10) }
func main() {
	runtime.LockOSThread()
	mutexName, _ := windows.UTF16PtrFromString("Local\\AndmoreAI.Desktop")
	instance, instanceErr := windows.CreateMutex(nil, false, mutexName)
	if instance != 0 {
		defer windows.CloseHandle(instance)
	}
	if instanceErr != nil {
		return
	}
	dir, err := os.UserConfigDir()
	if err != nil {
		warning("无法读取 Windows 用户存储目录")
		return
	}
	dir = filepath.Join(dir, "AndmoreAI")
	if err = os.MkdirAll(dir, 0700); err != nil {
		warning("无法创建 Andmore 存储目录")
		return
	}
	stateFile := filepath.Join(dir, "desktop.dpapi")
	state, err := loadState(stateFile)
	if err != nil {
		warning("无法读取本机加密数据，请用原 Windows 账号打开")
		return
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		warning("无法启动本机界面")
		return
	}
	defer listener.Close()
	done := make(chan struct{}, 1)
	a := &app{data: state, save: func(next appData) error { return saveState(stateFile, next) }, key: id(), busy: make(chan struct{}, 1),
		close: func() {
			select {
			case done <- struct{}{}:
			default:
			}
		}}
	server := &http.Server{Handler: a.handler(listener.Addr().String()), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 12 * time.Second,
		WriteTimeout: 7 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 16 << 10}
	defer server.Close()
	go func() { _ = server.Serve(listener) }()
	remote, cancelRemote := context.WithCancel(context.Background())
	watcherDone := make(chan struct{})
	go func() {
		defer close(watcherDone)
		a.watchRemote(remote)
	}()
	defer func() {
		cancelRemote()
		a.mu.Lock()
		if a.remoteCancel != nil {
			a.remoteCancel()
		}
		a.mu.Unlock()
		select {
		case <-watcherDone:
		case <-time.After(14 * time.Second):
		}
	}()
	url := "http://" + listener.Addr().String() + "/#" + a.key
	window := webview.NewWithOptions(webview.WebViewOptions{
		DataPath: filepath.Join(dir, "WebView"), AutoFocus: true,
		WindowOptions: webview.WindowOptions{Title: "Andmore AI " + desktopVersion, Width: 1180, Height: 780, Center: true},
	})
	if window != nil {
		defer window.Destroy()
		go func() { <-done; window.Dispatch(window.Terminate) }()
		window.Navigate(url)
		window.Run()
		return
	}
	res, _, _ := shellExecute.Call(0, utf("open"), utf(url), 0, 0, 1)
	if res <= 32 {
		warning("请安装 Microsoft Edge WebView2 Runtime，再打开 Andmore")
		return
	}
	signal.Notify(doneSignal(), os.Interrupt, syscall.SIGTERM)
	<-done
}
func doneSignal() chan os.Signal {
	c := make(chan os.Signal, 1)
	go func() { <-c; os.Exit(0) }()
	return c
}

func loadState(path string) (appData, error) {
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		return initData(), nil
	}
	if err != nil {
		return appData{}, err
	}
	raw, err := protect(b, true)
	if err != nil {
		return appData{}, err
	}
	next := initData()
	if err = json.Unmarshal(raw, &next); err != nil {
		return appData{}, err
	}
	return next, nil
}
func saveState(path string, data appData) error {
	raw, err := json.Marshal(data)
	if err != nil {
		return err
	}
	b, err := protect(raw, false)
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(path), ".andmore-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	defer f.Close()
	if _, err = f.Write(b); err != nil {
		return err
	}
	if err = f.Sync(); err != nil {
		return err
	}
	if err = f.Close(); err != nil {
		return err
	}
	from, _ := windows.UTF16PtrFromString(f.Name())
	to, _ := windows.UTF16PtrFromString(path)
	return windows.MoveFileEx(from, to, windows.MOVEFILE_REPLACE_EXISTING|windows.MOVEFILE_WRITE_THROUGH)
}
func protect(payload []byte, decrypt bool) ([]byte, error) {
	if len(payload) == 0 {
		return nil, errors.New("empty DPAPI payload")
	}
	in := windows.DataBlob{Size: uint32(len(payload)), Data: &payload[0]}
	var out windows.DataBlob
	var err error
	if decrypt {
		err = windows.CryptUnprotectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	} else {
		err = windows.CryptProtectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out)
	}
	if err != nil {
		return nil, err
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return append([]byte{}, unsafe.Slice(out.Data, out.Size)...), nil
}
