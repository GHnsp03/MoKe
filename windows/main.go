package main

import (
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf16"
	"unsafe"
)

var (
	user32   = syscall.NewLazyDLL("user32.dll")
	shell32  = syscall.NewLazyDLL("shell32.dll")
	kernel32 = syscall.NewLazyDLL("kernel32.dll")
	dwmapi   = syscall.NewLazyDLL("dwmapi.dll")

	procSendInput             = user32.NewProc("SendInput")
	procRegisterClassExW      = user32.NewProc("RegisterClassExW")
	procCreateWindowExW       = user32.NewProc("CreateWindowExW")
	procDefWindowProcW        = user32.NewProc("DefWindowProcW")
	procGetMessageW           = user32.NewProc("GetMessageW")
	procTranslateMessage      = user32.NewProc("TranslateMessage")
	procDispatchMessageW      = user32.NewProc("DispatchMessageW")
	procPostMessageW          = user32.NewProc("PostMessageW")
	procPostQuitMessage       = user32.NewProc("PostQuitMessage")
	procSetForegroundWindow   = user32.NewProc("SetForegroundWindow")
	procGetForegroundWindow   = user32.NewProc("GetForegroundWindow")
	procBringWindowToTop      = user32.NewProc("BringWindowToTop")
	procShowWindow            = user32.NewProc("ShowWindow")
	procIsIconic              = user32.NewProc("IsIconic")
	procIsWindowVisible       = user32.NewProc("IsWindowVisible")
	procGetWindowTextW        = user32.NewProc("GetWindowTextW")
	procGetWindowTextLengthW  = user32.NewProc("GetWindowTextLengthW")
	procGetClassNameW         = user32.NewProc("GetClassNameW")
	procGetWindowLongW        = user32.NewProc("GetWindowLongW")
	procGetWindowThreadProcId = user32.NewProc("GetWindowThreadProcessId")
	procAttachThreadInput     = user32.NewProc("AttachThreadInput")
	procEnumWindows           = user32.NewProc("EnumWindows")
	procEnumDisplayMonitors   = user32.NewProc("EnumDisplayMonitors")
	procMonitorFromWindow     = user32.NewProc("MonitorFromWindow")
	procGetMonitorInfoW       = user32.NewProc("GetMonitorInfoW")
	procSetWindowPos          = user32.NewProc("SetWindowPos")
	procOpenClipboard         = user32.NewProc("OpenClipboard")
	procCloseClipboard        = user32.NewProc("CloseClipboard")
	procEmptyClipboard        = user32.NewProc("EmptyClipboard")
	procSetClipboardData      = user32.NewProc("SetClipboardData")
	procGetCursorPos          = user32.NewProc("GetCursorPos")
	procLoadIconW             = user32.NewProc("LoadIconW")
	procCreatePopupMenu       = user32.NewProc("CreatePopupMenu")
	procDestroyMenu           = user32.NewProc("DestroyMenu")
	procAppendMenuW           = user32.NewProc("AppendMenuW")
	procTrackPopupMenu        = user32.NewProc("TrackPopupMenu")
	procMessageBoxW           = user32.NewProc("MessageBoxW")
	procRegisterWindowMessage = user32.NewProc("RegisterWindowMessageW")

	procShellNotifyIconW       = shell32.NewProc("Shell_NotifyIconW")
	procGetModuleHandleW       = kernel32.NewProc("GetModuleHandleW")
	procCreateMutexW           = kernel32.NewProc("CreateMutexW")
	procGetCurrentThreadId     = kernel32.NewProc("GetCurrentThreadId")
	procOpenProcess            = kernel32.NewProc("OpenProcess")
	procCloseHandle            = kernel32.NewProc("CloseHandle")
	procQueryFullProcessImageW = kernel32.NewProc("QueryFullProcessImageNameW")
	procGlobalAlloc            = kernel32.NewProc("GlobalAlloc")
	procGlobalFree             = kernel32.NewProc("GlobalFree")
	procGlobalLock             = kernel32.NewProc("GlobalLock")
	procGlobalUnlock           = kernel32.NewProc("GlobalUnlock")
	procDwmGetWindowAttribute  = dwmapi.NewProc("DwmGetWindowAttribute")

	brightMu      sync.Mutex
	clipMu        sync.Mutex
	pinnedMu      sync.Mutex
	globalCfgPath string
	globalPrmPath string
	trayHwnd      uintptr
	wmTaskbar     uint32
	wndProcPtr    = syscall.NewCallback(trayWndProc)
	enumWinPtr    = syscall.NewCallback(enumWindowsCb)
	enumMonPtr    = syscall.NewCallback(enumMonitorsCb)
	cachedPinned  []PinnedApp
)

const (
	inputMouseType = 0
	inputKbdType   = 1

	mouseEventMove       = 0x0001
	mouseEventLeftDown   = 0x0002
	mouseEventLeftUp     = 0x0004
	mouseEventRightDown  = 0x0008
	mouseEventRightUp    = 0x0010
	mouseEventMiddleDown = 0x0020
	mouseEventMiddleUp   = 0x0040
	mouseEventWheel      = 0x0800
	mouseEventHWheel     = 0x1000

	keyEventExtended = 0x0001
	keyEventKeyUp    = 0x0002
	keyEventUnicode  = 0x0004

	wmCommand   = 0x0111
	wmDestroy   = 0x0002
	wmLButtonUp = 0x0202
	wmRButtonUp = 0x0205
	wmTrayIcon  = 0x8001

	nimAdd    = 0x00000000
	nimDelete = 0x00000002
	nifMsg    = 0x00000001
	nifIcon   = 0x00000002
	nifTip    = 0x00000004

	mfString    = 0x0000
	mfGrayed    = 0x0001
	mfChecked   = 0x0008
	mfSeparator = 0x0800

	idInfoIP      = 1000
	idOpenConfig  = 1001
	idOpenPrompts = 1002
	idOpenFolder  = 1003
	idToggleAuto  = 1004
	idExit        = 1005

	swMaximize = 3
	swMinimize = 6
	swRestore  = 9
)

type mouseInput struct {
	Dx, Dy    int32
	MouseData uint32
	Flags     uint32
	Time      uint32
	ExtraInfo uintptr
}

type inputMouse struct {
	Type uint32
	_    [unsafe.Alignof(uintptr(0)) - 4]byte
	Mi   mouseInput
}

type keybdInput struct {
	Vk, Scan  uint16
	Flags     uint32
	Time      uint32
	ExtraInfo uintptr
}

type inputKB struct {
	Type uint32
	_    [unsafe.Alignof(uintptr(0)) - 4]byte
	Ki   keybdInput
	_    [8]byte
}

type wndClassExW struct {
	CbSize        uint32
	Style         uint32
	LpfnWndProc   uintptr
	CbClsExtra    int32
	CbWndExtra    int32
	HInstance     uintptr
	HIcon         uintptr
	HCursor       uintptr
	HbrBackground uintptr
	LpszMenuName  *uint16
	LpszClassName *uint16
	HIconSm       uintptr
}

type notifyIconDataW struct {
	CbSize           uint32
	HWnd             uintptr
	UID              uint32
	UFlags           uint32
	UCallbackMessage uint32
	HIcon            uintptr
	SzTip            [128]uint16
	DwState          uint32
	DwStateMask      uint32
	SzInfo           [256]uint16
	UVersion         uint32
	SzInfoTitle      [64]uint16
	DwInfoFlags      uint32
	GuidItem         [16]byte
	HBalloonIcon     uintptr
}

type point struct {
	X, Y int32
}

type winMsg struct {
	HWnd    uintptr
	Message uint32
	WParam  uintptr
	LParam  uintptr
	Time    uint32
	Pt      point
}

type rect struct {
	Left, Top, Right, Bottom int32
}

type monitorInfo struct {
	CbSize    uint32
	RcMonitor rect
	RcWork    rect
	DwFlags   uint32
}

type WindowInfo struct {
	Hwnd      int64  `json:"hwnd"`
	Title     string `json:"title"`
	Proc      string `json:"proc"`
	Active    bool   `json:"active"`
	Minimized bool   `json:"minimized"`
}

type PinnedApp struct {
	Name   string `json:"name"`
	Lnk    string `json:"lnk"`
	Target string `json:"target"`
}

type AppsPayload struct {
	Windows []WindowInfo `json:"windows"`
	Pinned  []PinnedApp  `json:"pinned"`
}

func u16Ptr(s string) *uint16 {
	p, _ := syscall.UTF16PtrFromString(s)
	return p
}

func showMsgBox(title, text string, flags uintptr) {
	_, _, _ = procMessageBoxW.Call(0, uintptr(unsafe.Pointer(u16Ptr(text))), uintptr(unsafe.Pointer(u16Ptr(title))), flags)
}

func sendMouse(inputs []inputMouse) {
	if len(inputs) == 0 {
		return
	}
	_, _, _ = procSendInput.Call(
		uintptr(len(inputs)),
		uintptr(unsafe.Pointer(&inputs[0])),
		unsafe.Sizeof(inputs[0]),
	)
}

func sendKB(inputs []inputKB) {
	if len(inputs) == 0 {
		return
	}
	_, _, _ = procSendInput.Call(
		uintptr(len(inputs)),
		uintptr(unsafe.Pointer(&inputs[0])),
		unsafe.Sizeof(inputs[0]),
	)
}

func moveMouse(dx, dy int32) {
	sendMouse([]inputMouse{{
		Type: inputMouseType,
		Mi: mouseInput{
			Dx:    dx,
			Dy:    dy,
			Flags: mouseEventMove,
		},
	}})
}

func clickMouse(btn, state string) {
	var downFlag, upFlag uint32
	switch btn {
	case "L":
		downFlag, upFlag = mouseEventLeftDown, mouseEventLeftUp
	case "R":
		downFlag, upFlag = mouseEventRightDown, mouseEventRightUp
	case "M":
		downFlag, upFlag = mouseEventMiddleDown, mouseEventMiddleUp
	default:
		return
	}

	switch state {
	case "D":
		sendMouse([]inputMouse{{Type: inputMouseType, Mi: mouseInput{Flags: downFlag}}})
	case "U":
		sendMouse([]inputMouse{{Type: inputMouseType, Mi: mouseInput{Flags: upFlag}}})
	case "T":
		sendMouse([]inputMouse{
			{Type: inputMouseType, Mi: mouseInput{Flags: downFlag}},
			{Type: inputMouseType, Mi: mouseInput{Flags: upFlag}},
		})
	}
}

func scrollMouse(delta int32, horiz bool) {
	flag := uint32(mouseEventWheel)
	if horiz {
		flag = mouseEventHWheel
	}
	sendMouse([]inputMouse{{
		Type: inputMouseType,
		Mi: mouseInput{
			MouseData: uint32(delta),
			Flags:     flag,
		},
	}})
}

func sendUnicodeText(text string) {
	if text == "" {
		return
	}
	units := utf16.Encode([]rune(text))
	inputs := make([]inputKB, 0, len(units)*2)
	for _, u := range units {
		inputs = append(inputs,
			inputKB{Type: inputKbdType, Ki: keybdInput{Scan: u, Flags: keyEventUnicode}},
			inputKB{Type: inputKbdType, Ki: keybdInput{Scan: u, Flags: keyEventUnicode | keyEventKeyUp}},
		)
	}
	sendKB(inputs)
}

func pasteTextViaClipboard(text string) {
	if text == "" {
		return
	}
	clipMu.Lock()
	defer clipMu.Unlock()

	norm := strings.ReplaceAll(strings.ReplaceAll(text, "\r\n", "\n"), "\n", "\r\n")
	units := utf16.Encode([]rune(norm + "\x00"))
	byteLen := uintptr(len(units) * 2)

	opened := false
	for i := 0; i < 6; i++ {
		r, _, _ := procOpenClipboard.Call(0)
		if r != 0 {
			opened = true
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if !opened {
		sendUnicodeText(text)
		return
	}

	_, _, _ = procEmptyClipboard.Call()
	hMem, _, _ := procGlobalAlloc.Call(0x0042, byteLen) // GHND
	if hMem != 0 {
		ptr, _, _ := procGlobalLock.Call(hMem)
		if ptr != 0 {
			dst := unsafe.Slice((*uint16)(unsafe.Pointer(ptr)), len(units))
			copy(dst, units)
			_, _, _ = procGlobalUnlock.Call(hMem)
			ret, _, _ := procSetClipboardData.Call(13, hMem) // CF_UNICODETEXT
			if ret == 0 {
				_, _, _ = procGlobalFree.Call(hMem)
			}
		} else {
			_, _, _ = procGlobalFree.Call(hMem)
		}
	}
	_, _, _ = procCloseClipboard.Call()

	time.Sleep(30 * time.Millisecond)
	sendKeyCombo([]uint16{0x11, 'V'})
}

func isExtendedKey(vk uint16) bool {
	switch vk {
	case 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C:
		return true
	default:
		return false
	}
}

func sendKeyCombo(vks []uint16) {
	if len(vks) == 0 {
		return
	}
	inputs := make([]inputKB, 0, len(vks)*2)
	for _, vk := range vks {
		var flags uint32
		if isExtendedKey(vk) {
			flags |= keyEventExtended
		}
		inputs = append(inputs, inputKB{Type: inputKbdType, Ki: keybdInput{Vk: vk, Flags: flags}})
	}
	for i := len(vks) - 1; i >= 0; i-- {
		vk := vks[i]
		flags := uint32(keyEventKeyUp)
		if isExtendedKey(vk) {
			flags |= keyEventExtended
		}
		inputs = append(inputs, inputKB{Type: inputKbdType, Ki: keybdInput{Vk: vk, Flags: flags}})
	}
	sendKB(inputs)
}

var keyMap = map[string]uint16{
	"BACK": 0x08, "BACKSPACE": 0x08,
	"TAB": 0x09,
	"ENTER": 0x0D, "RETURN": 0x0D,
	"SHIFT": 0x10,
	"CTRL": 0x11, "CONTROL": 0x11,
	"ALT": 0x12,
	"ESC": 0x1B, "ESCAPE": 0x1B,
	"SPACE": 0x20,
	"PGUP": 0x21, "PAGEUP": 0x21,
	"PGDN": 0x22, "PAGEDOWN": 0x22,
	"END": 0x23,
	"HOME": 0x24,
	"LEFT": 0x25, "UP": 0x26, "RIGHT": 0x27, "DOWN": 0x28,
	"PRINT": 0x2C, "PRINTSCREEN": 0x2C,
	"INS": 0x2D, "INSERT": 0x2D,
	"DEL": 0x2E, "DELETE": 0x2E,
	"WIN": 0x5B, "LWIN": 0x5B,
	"ADD": 0x6B, "PLUS": 0x6B,
	"SUB": 0x6D, "MINUS": 0x6D,
	"F1": 0x70, "F2": 0x71, "F3": 0x72, "F4": 0x73,
	"F5": 0x74, "F6": 0x75, "F7": 0x76, "F8": 0x77,
	"F9": 0x78, "F10": 0x79, "F11": 0x7A, "F12": 0x7B,
	"MUTE": 0xAD, "VOL-": 0xAE, "VOLDOWN": 0xAE,
	"VOL+": 0xAF, "VOLUP": 0xAF, "PAUSE": 0xB3, "PLAY": 0xB3,
}

func parseKeyToken(tok string) (uint16, bool) {
	t := strings.ToUpper(strings.TrimSpace(tok))
	if vk, ok := keyMap[t]; ok {
		return vk, true
	}
	if len(t) == 1 {
		ch := t[0]
		if (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') {
			return uint16(ch), true
		}
	}
	return 0, false
}

func executeKeySpec(spec string) {
	steps := strings.Split(spec, ";")
	for i, step := range steps {
		step = strings.TrimSpace(step)
		if step == "" {
			continue
		}
		if strings.HasPrefix(strings.ToUpper(step), "WAIT:") {
			ms, err := strconv.Atoi(strings.TrimPrefix(strings.ToUpper(step), "WAIT:"))
			if err == nil && ms > 0 && ms <= 5000 {
				time.Sleep(time.Duration(ms) * time.Millisecond)
			}
			continue
		}
		parts := strings.Split(step, "+")
		var vks []uint16
		for _, p := range parts {
			if vk, ok := parseKeyToken(p); ok {
				vks = append(vks, vk)
			}
		}
		if len(vks) > 0 {
			sendKeyCombo(vks)
		}
		if i < len(steps)-1 {
			time.Sleep(20 * time.Millisecond)
		}
	}
}

func adjustBrightness(delta int) {
	go func() {
		brightMu.Lock()
		defer brightMu.Unlock()
		ps := fmt.Sprintf(
			"$b=(Get-WmiObject -Namespace root/WMI -Class WmiMonitorBrightness).CurrentBrightness + (%d); "+
				"if($b -gt 100){$b=100}; if($b -lt 5){$b=5}; "+
				"(Get-WmiObject -Namespace root/WMI -Class WmiMonitorBrightnessMethods).WmiSetBrightness(1,$b)",
			delta,
		)
		cmd := exec.Command("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps)
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		_ = cmd.Run()
	}()
}

// --- Akende loetelu, Taskbari äpid ja Landscape/Portrait paigutus ---

var (
	enumWinList []WindowInfo
	enumWinMu   sync.Mutex
	fgWinCur    uintptr
)

func getWindowTitle(hwnd uintptr) string {
	length, _, _ := procGetWindowTextLengthW.Call(hwnd)
	if length == 0 {
		return ""
	}
	buf := make([]uint16, length+1)
	_, _, _ = procGetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), length+1)
	return syscall.UTF16ToString(buf)
}

func getWindowClass(hwnd uintptr) string {
	buf := make([]uint16, 128)
	n, _, _ := procGetClassNameW.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), 128)
	if n == 0 {
		return ""
	}
	return syscall.UTF16ToString(buf[:n])
}

func getProcessExeName(hwnd uintptr) string {
	var pid uint32
	_, _, _ = procGetWindowThreadProcId.Call(hwnd, uintptr(unsafe.Pointer(&pid)))
	if pid == 0 {
		return ""
	}
	hProc, _, _ := procOpenProcess.Call(0x1000, 0, uintptr(pid)) // PROCESS_QUERY_LIMITED_INFORMATION
	if hProc == 0 {
		return ""
	}
	defer procCloseHandle.Call(hProc)
	buf := make([]uint16, 512)
	size := uint32(len(buf))
	r, _, _ := procQueryFullProcessImageW.Call(hProc, 0, uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&size)))
	if r == 0 {
		return ""
	}
	full := syscall.UTF16ToString(buf[:size])
	return filepath.Base(full)
}

func enumWindowsCb(hwnd, lParam uintptr) uintptr {
	vis, _, _ := procIsWindowVisible.Call(hwnd)
	if vis == 0 {
		return 1
	}
	var cloaked uint32
	_, _, _ = procDwmGetWindowAttribute.Call(hwnd, 14, uintptr(unsafe.Pointer(&cloaked)), 4)
	if cloaked != 0 {
		return 1
	}
	const gwlExStyle = ^uintptr(19) // -20
	exStyle, _, _ := procGetWindowLongW.Call(hwnd, gwlExStyle)
	const wsExToolWindow = 0x00000080
	const wsExAppWindow = 0x00040000
	if (exStyle&wsExToolWindow) != 0 && (exStyle&wsExAppWindow) == 0 {
		return 1
	}
	title := strings.TrimSpace(getWindowTitle(hwnd))
	if title == "" {
		return 1
	}
	cls := getWindowClass(hwnd)
	if cls == "Progman" || cls == "Shell_TrayWnd" || cls == "WorkerW" || cls == "Windows.UI.Core.CoreWindow" {
		return 1
	}
	proc := getProcessExeName(hwnd)
	if strings.EqualFold(proc, "MoKeReceiver.exe") {
		return 1
	}
	iconic, _, _ := procIsIconic.Call(hwnd)
	enumWinList = append(enumWinList, WindowInfo{
		Hwnd:      int64(hwnd),
		Title:     title,
		Proc:      strings.TrimSuffix(proc, filepath.Ext(proc)),
		Active:    hwnd == fgWinCur,
		Minimized: iconic != 0,
	})
	return 1
}

func listOpenWindows() []WindowInfo {
	enumWinMu.Lock()
	defer enumWinMu.Unlock()
	enumWinList = nil
	fgWinCur, _, _ = procGetForegroundWindow.Call()
	_, _, _ = procEnumWindows.Call(enumWinPtr, 0)
	res := make([]WindowInfo, len(enumWinList))
	copy(res, enumWinList)
	return res
}

func refreshPinnedApps() {
	ps := `$sh = New-Object -ComObject WScript.Shell; ` +
		`$dir = Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar'; ` +
		`Get-ChildItem -Path (Join-Path $dir '*.lnk') -ErrorAction SilentlyContinue | ForEach-Object { ` +
		`$sc = $sh.CreateShortcut($_.FullName); ` +
		`"$($_.BaseName)|$($_.FullName)|$($sc.TargetPath)" }`
	cmd := exec.Command("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", ps)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	out, err := cmd.Output()
	if err != nil {
		return
	}
	var list []PinnedApp
	for _, line := range strings.Split(string(out), "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		parts := strings.SplitN(line, "|", 3)
		if len(parts) == 3 {
			targetExe := strings.ToLower(filepath.Base(strings.TrimSpace(parts[2])))
			list = append(list, PinnedApp{
				Name:   strings.TrimSpace(parts[0]),
				Lnk:    strings.TrimSpace(parts[1]),
				Target: strings.TrimSuffix(targetExe, filepath.Ext(targetExe)),
			})
		}
	}
	pinnedMu.Lock()
	cachedPinned = list
	pinnedMu.Unlock()
}

func getPinnedApps() []PinnedApp {
	pinnedMu.Lock()
	if len(cachedPinned) == 0 {
		pinnedMu.Unlock()
		refreshPinnedApps()
		pinnedMu.Lock()
	}
	res := make([]PinnedApp, len(cachedPinned))
	copy(res, cachedPinned)
	pinnedMu.Unlock()
	return res
}

func activateWindow(hwnd uintptr) {
	iconic, _, _ := procIsIconic.Call(hwnd)
	if iconic != 0 {
		_, _, _ = procShowWindow.Call(hwnd, swRestore)
	}
	fg, _, _ := procGetForegroundWindow.Call()
	if fg == hwnd {
		return
	}
	curTid, _, _ := procGetCurrentThreadId.Call()
	var fgPid uint32
	fgTid, _, _ := procGetWindowThreadProcId.Call(fg, uintptr(unsafe.Pointer(&fgPid)))
	if fgTid != 0 && fgTid != curTid {
		_, _, _ = procAttachThreadInput.Call(curTid, fgTid, 1)
		_, _, _ = procSetForegroundWindow.Call(hwnd)
		_, _, _ = procBringWindowToTop.Call(hwnd)
		_, _, _ = procAttachThreadInput.Call(curTid, fgTid, 0)
	} else {
		_, _, _ = procSetForegroundWindow.Call(hwnd)
		_, _, _ = procBringWindowToTop.Call(hwnd)
	}
}

func toggleWindowState(hwnd uintptr) {
	fg, _, _ := procGetForegroundWindow.Call()
	iconic, _, _ := procIsIconic.Call(hwnd)
	if hwnd == fg && iconic == 0 {
		_, _, _ = procShowWindow.Call(hwnd, swMinimize)
	} else {
		activateWindow(hwnd)
	}
}

func launchOrTogglePinned(lnkPath, targetProc string) {
	wins := listOpenWindows()
	if targetProc != "" {
		for _, w := range wins {
			if strings.EqualFold(w.Proc, targetProc) {
				toggleWindowState(uintptr(w.Hwnd))
				return
			}
		}
	}
	if lnkPath != "" {
		cmd := exec.Command("cmd", "/c", "start", "", lnkPath)
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		_ = cmd.Start()
	}
}

var (
	enumMons   []uintptr
	enumMonsMu sync.Mutex
)

func enumMonitorsCb(hMon, hdc, lprc, lParam uintptr) uintptr {
	enumMons = append(enumMons, hMon)
	return 1
}

func getMonitorWorkArea(hMon uintptr) (rect, bool) {
	var mi monitorInfo
	mi.CbSize = uint32(unsafe.Sizeof(mi))
	r, _, _ := procGetMonitorInfoW.Call(hMon, uintptr(unsafe.Pointer(&mi)))
	return mi.RcWork, r != 0
}

func tileActiveWindow(mode string) {
	hwnd, _, _ := procGetForegroundWindow.Call()
	if hwnd == 0 {
		return
	}
	hMon, _, _ := procMonitorFromWindow.Call(hwnd, 2) // MONITOR_DEFAULTTONEAREST
	if hMon == 0 {
		return
	}
	work, ok := getMonitorWorkArea(hMon)
	if !ok {
		return
	}
	w := work.Right - work.Left
	h := work.Bottom - work.Top
	isPortrait := h > w

	const swpNoZOrder = 0x0004
	const swpNoActivate = 0x0010

	switch mode {
	case "FULL":
		_, _, _ = procShowWindow.Call(hwnd, swMaximize)
	case "HALF1":
		_, _, _ = procShowWindow.Call(hwnd, swRestore)
		if isPortrait {
			_, _, _ = procSetWindowPos.Call(hwnd, 0, uintptr(work.Left), uintptr(work.Top), uintptr(w), uintptr(h/2), swpNoZOrder|swpNoActivate)
		} else {
			_, _, _ = procSetWindowPos.Call(hwnd, 0, uintptr(work.Left), uintptr(work.Top), uintptr(w/2), uintptr(h), swpNoZOrder|swpNoActivate)
		}
	case "HALF2":
		_, _, _ = procShowWindow.Call(hwnd, swRestore)
		if isPortrait {
			_, _, _ = procSetWindowPos.Call(hwnd, 0, uintptr(work.Left), uintptr(work.Top+h/2), uintptr(w), uintptr(h-h/2), swpNoZOrder|swpNoActivate)
		} else {
			_, _, _ = procSetWindowPos.Call(hwnd, 0, uintptr(work.Left+w/2), uintptr(work.Top), uintptr(w-w/2), uintptr(h), swpNoZOrder|swpNoActivate)
		}
	case "NEXT":
		enumMonsMu.Lock()
		enumMons = nil
		_, _, _ = procEnumDisplayMonitors.Call(0, 0, enumMonPtr, 0)
		mons := make([]uintptr, len(enumMons))
		copy(mons, enumMons)
		enumMonsMu.Unlock()

		if len(mons) < 2 {
			return
		}
		idx := 0
		for i, m := range mons {
			if m == hMon {
				idx = i
				break
			}
		}
		nextMon := mons[(idx+1)%len(mons)]
		nextWork, ok2 := getMonitorWorkArea(nextMon)
		if !ok2 {
			return
		}
		nw := nextWork.Right - nextWork.Left
		nh := nextWork.Bottom - nextWork.Top
		_, _, _ = procShowWindow.Call(hwnd, swRestore)
		_, _, _ = procSetWindowPos.Call(hwnd, 0, uintptr(nextWork.Left), uintptr(nextWork.Top), uintptr(nw), uintptr(nh), swpNoZOrder|swpNoActivate)
		_, _, _ = procShowWindow.Call(hwnd, swMaximize)
	}
}

// --- Seadistusfailid ja HTTP server ---

const defaultConfigTxt = `# MoKe nuppude seadistusfail (muuda julgelt Notepadiga!)
# Formaat: Silt | Tüüp | Käsk | Grupp (riba1, riba2, riba3, ring) | Valikuline: KEEP (jätab Ringi lahti)

„ | TEXT | „ | riba1
“ | TEXT | “ | riba1
’ | TEXT | ’ | riba1
– | TEXT | – | riba1
Reserv | TEXT | … | riba1

Ins | KEY | INS | riba2
Del | KEY | DEL | riba2
Ctrl+↵ | KEY | CTRL+ENTER | riba2
Lõikel. | KEY | WIN+V | riba2
Lõige | KEY | WIN+SHIFT+S | riba2

Redo | KEY | CTRL+Y | riba3
Undo | KEY | CTRL+Z | riba3
Cut | KEY | CTRL+X | riba3
Paste | KEY | CTRL+V | riba3
Copy | KEY | CTRL+C | riba3

Bright+ | BRIGHT | 10 | ring | KEEP
Bright- | BRIGHT | -10 | ring | KEEP
F11 | KEY | F11 | ring
Print | KEY | PRINT | ring
Task | KEY | CTRL+SHIFT+ESC | ring
Pause | KEY | PAUSE | ring
Vol+ | KEY | VOL+ | ring | KEEP
Vol- | KEY | VOL- | ring | KEEP
Mute | KEY | MUTE | ring
Voice | KEY | WIN+H | ring
`

const defaultPromptsTxt = `# MoKe korduvad tekstid / AI promptid
# Pane iga pealkiri nurksulgudesse [Pealkiri] ja järgnevatele ridadele tekst ise.

[AI: Kokkuvõte eesti keeles]
Tee sellest tekstist lühike ja selge kokkuvõte 5 punktina eesti keeles:

[AI: Paranda sõnastust]
Paranda järgneva teksti õigekiri ja tee sõnastus sujuvamaks, säilitades algse mõtte:

[Kiri: Tänan vastuse eest]
Tere!

Tänan kiire vastuse eest. Vaatan materjalid üle ja annan esimesel võimalusel märku.

Parimate soovidega
`

func ensureFiles() (string, string) {
	exePath, err := os.Executable()
	dir := "."
	if err == nil {
		dir = filepath.Dir(exePath)
	}
	cfgPath := filepath.Join(dir, "config.txt")
	if _, err := os.Stat(cfgPath); os.IsNotExist(err) {
		_ = os.WriteFile(cfgPath, []byte(defaultConfigTxt), 0644)
	}
	prmPath := filepath.Join(dir, "prompts.txt")
	if _, err := os.Stat(prmPath); os.IsNotExist(err) {
		_ = os.WriteFile(prmPath, []byte(defaultPromptsTxt), 0644)
	}
	return cfgPath, prmPath
}

func startHttpServer(cfgPath, prmPath string) {
	mux := http.NewServeMux()

	mux.HandleFunc("/config.txt", func(w http.ResponseWriter, r *http.Request) {
		data, err := os.ReadFile(cfgPath)
		if err != nil {
			http.Error(w, "config.txt puudub", http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = w.Write(data)
	})

	mux.HandleFunc("/prompts.txt", func(w http.ResponseWriter, r *http.Request) {
		data, err := os.ReadFile(prmPath)
		if err != nil {
			http.Error(w, "prompts.txt puudub", http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "text/plain; charset=utf-8")
		_, _ = w.Write(data)
	})

	mux.HandleFunc("/paste", func(w http.ResponseWriter, r *http.Request) {
		body, err := io.ReadAll(io.LimitReader(r.Body, 256*1024))
		if err != nil {
			http.Error(w, "Viga", http.StatusBadRequest)
			return
		}
		go pasteTextViaClipboard(string(body))
		w.WriteHeader(http.StatusOK)
	})

	mux.HandleFunc("/apps", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("refresh") == "1" {
			refreshPinnedApps()
		}
		payload := AppsPayload{
			Windows: listOpenWindows(),
			Pinned:  getPinnedApps(),
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(payload)
	})

	mux.HandleFunc("/app-action", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Hwnd   int64  `json:"hwnd"`
			Lnk    string `json:"lnk"`
			Target string `json:"target"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Vigane JSON", http.StatusBadRequest)
			return
		}
		if req.Hwnd != 0 {
			toggleWindowState(uintptr(req.Hwnd))
		} else {
			launchOrTogglePinned(req.Lnk, req.Target)
		}
		w.WriteHeader(http.StatusOK)
	})

	_ = http.ListenAndServe(":47778", mux)
}

func getLocalIPs() []string {
	var ips []string
	ifaces, err := net.Interfaces()
	if err != nil {
		return ips
	}
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, addr := range addrs {
			if ipNet, ok := addr.(*net.IPNet); ok {
				if ip4 := ipNet.IP.To4(); ip4 != nil {
					ips = append(ips, ip4.String())
				}
			}
		}
	}
	return ips
}

func startUdpServer() {
	const udpPort = 47777
	addr := net.UDPAddr{Port: udpPort, IP: net.IPv4zero}
	conn, err := net.ListenUDP("udp4", &addr)
	if err != nil {
		showMsgBox("MoKe Receiver viga", fmt.Sprintf("Port %d on juba hõivatud:\n%v", udpPort, err), 0x10)
		os.Exit(1)
		return
	}
	defer conn.Close()

	hostname, _ := os.Hostname()
	if hostname == "" {
		hostname = "Windows-PC"
	}

	buf := make([]byte, 8192)
	for {
		n, remote, err := conn.ReadFromUDP(buf)
		if err != nil {
			continue
		}
		msg := string(buf[:n])

		if msg == "MOKE_DISCOVER" {
			_, _ = conn.WriteToUDP([]byte("MOKE_HERE "+hostname), remote)
			continue
		}

		if strings.HasPrefix(msg, "T ") {
			sendUnicodeText(msg[2:])
			continue
		}

		if strings.HasPrefix(msg, "K ") {
			go executeKeySpec(msg[2:])
			continue
		}

		parts := strings.Fields(msg)
		if len(parts) == 0 {
			continue
		}

		switch parts[0] {
		case "M":
			if len(parts) >= 3 {
				dx, err1 := strconv.Atoi(parts[1])
				dy, err2 := strconv.Atoi(parts[2])
				if err1 == nil && err2 == nil {
					moveMouse(int32(dx), int32(dy))
				}
			}
		case "C":
			if len(parts) >= 3 {
				clickMouse(parts[1], parts[2])
			}
		case "W":
			if len(parts) >= 2 {
				d, err := strconv.Atoi(parts[1])
				if err == nil {
					scrollMouse(int32(d), false)
				}
			}
		case "H":
			if len(parts) >= 2 {
				d, err := strconv.Atoi(parts[1])
				if err == nil {
					scrollMouse(int32(d), true)
				}
			}
		case "B":
			if len(parts) >= 2 {
				count, err := strconv.Atoi(parts[1])
				if err == nil && count > 0 && count <= 200 {
					for i := 0; i < count; i++ {
						sendKeyCombo([]uint16{0x08})
					}
				}
			}
		case "BRIGHT":
			if len(parts) >= 2 {
				d, err := strconv.Atoi(parts[1])
				if err == nil {
					adjustBrightness(d)
				}
			}
		case "TILE":
			if len(parts) >= 2 {
				mode := parts[1]
				go tileActiveWindow(mode)
			}
		}
	}
}

const regRunKey = `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`
const regValName = "MoKeReceiver"

func isAutostartEnabled() bool {
	cmd := exec.Command("reg", "query", regRunKey, "/v", regValName)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	return cmd.Run() == nil
}

func toggleAutostart() {
	if isAutostartEnabled() {
		cmd := exec.Command("reg", "delete", regRunKey, "/v", regValName, "/f")
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		_ = cmd.Run()
	} else {
		exePath, err := os.Executable()
		if err != nil {
			return
		}
		cmd := exec.Command("reg", "add", regRunKey, "/v", regValName, "/t", "REG_SZ", "/d", `"`+exePath+`"`, "/f")
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		_ = cmd.Run()
	}
}

func addTrayIcon(hwnd uintptr) {
	icon, _, _ := procLoadIconW.Call(0, 32512)
	var nid notifyIconDataW
	nid.CbSize = uint32(unsafe.Sizeof(nid))
	nid.HWnd = hwnd
	nid.UID = 1
	nid.UFlags = nifMsg | nifIcon | nifTip
	nid.UCallbackMessage = wmTrayIcon
	nid.HIcon = icon
	tip, _ := syscall.UTF16FromString("MoKe Receiver (töötab taustal)")
	copy(nid.SzTip[:], tip)
	_, _, _ = procShellNotifyIconW.Call(nimAdd, uintptr(unsafe.Pointer(&nid)))
}

func removeTrayIcon(hwnd uintptr) {
	var nid notifyIconDataW
	nid.CbSize = uint32(unsafe.Sizeof(nid))
	nid.HWnd = hwnd
	nid.UID = 1
	_, _, _ = procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
}

func showTrayMenu(hwnd uintptr) {
	menu, _, _ := procCreatePopupMenu.Call()
	if menu == 0 {
		return
	}
	defer procDestroyMenu.Call(menu)

	ips := getLocalIPs()
	ipLabel := "IP: puudub"
	if len(ips) > 0 {
		ipLabel = "IP: " + strings.Join(ips, " / ")
	}
	_, _, _ = procAppendMenuW.Call(menu, mfString|mfGrayed, idInfoIP, uintptr(unsafe.Pointer(u16Ptr(ipLabel))))
	_, _, _ = procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	_, _, _ = procAppendMenuW.Call(menu, mfString, idOpenConfig, uintptr(unsafe.Pointer(u16Ptr("Ava seaded (config.txt)"))))
	_, _, _ = procAppendMenuW.Call(menu, mfString, idOpenPrompts, uintptr(unsafe.Pointer(u16Ptr("Ava tekstid (prompts.txt)"))))
	_, _, _ = procAppendMenuW.Call(menu, mfString, idOpenFolder, uintptr(unsafe.Pointer(u16Ptr("Ava MoKe kaust"))))

	autoFlags := uintptr(mfString)
	if isAutostartEnabled() {
		autoFlags |= mfChecked
	}
	_, _, _ = procAppendMenuW.Call(menu, autoFlags, idToggleAuto, uintptr(unsafe.Pointer(u16Ptr("Käivita koos Windowsiga"))))
	_, _, _ = procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	_, _, _ = procAppendMenuW.Call(menu, mfString, idExit, uintptr(unsafe.Pointer(u16Ptr("Välju"))))

	var pt point
	_, _, _ = procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	_, _, _ = procSetForegroundWindow.Call(hwnd)
	_, _, _ = procTrackPopupMenu.Call(menu, 0x0000, uintptr(pt.X), uintptr(pt.Y), 0, hwnd, 0)
	_, _, _ = procPostMessageW.Call(hwnd, 0, 0, 0)
}

func trayWndProc(hwnd, msg, wParam, lParam uintptr) uintptr {
	m := uint32(msg)
	if wmTaskbar != 0 && m == wmTaskbar {
		addTrayIcon(hwnd)
		return 0
	}
	switch m {
	case wmTrayIcon:
		if lParam == wmRButtonUp || lParam == wmLButtonUp {
			showTrayMenu(hwnd)
		}
		return 0
	case wmCommand:
		switch uint32(wParam & 0xFFFF) {
		case idOpenConfig:
			_ = exec.Command("notepad.exe", globalCfgPath).Start()
		case idOpenPrompts:
			_ = exec.Command("notepad.exe", globalPrmPath).Start()
		case idOpenFolder:
			_ = exec.Command("explorer.exe", filepath.Dir(globalCfgPath)).Start()
		case idToggleAuto:
			toggleAutostart()
		case idExit:
			removeTrayIcon(hwnd)
			_, _, _ = procPostQuitMessage.Call(0)
		}
		return 0
	case wmDestroy:
		removeTrayIcon(hwnd)
		_, _, _ = procPostQuitMessage.Call(0)
		return 0
	}
	ret, _, _ := procDefWindowProcW.Call(hwnd, msg, wParam, lParam)
	return ret
}

func main() {
	runtime.LockOSThread()

	_, _, err := procCreateMutexW.Call(0, 0, uintptr(unsafe.Pointer(u16Ptr("Local\\MoKeReceiverSingleInstance"))))
	if errno, ok := err.(syscall.Errno); ok && errno == 183 {
		showMsgBox("MoKe Receiver", "MoKe Receiver töötab juba all tegumiribal (kella juures)!", 0x40)
		return
	}

	globalCfgPath, globalPrmPath = ensureFiles()
	go refreshPinnedApps()
	go startHttpServer(globalCfgPath, globalPrmPath)
	go startUdpServer()

	hInst, _, _ := procGetModuleHandleW.Call(0)
	clsName := u16Ptr("MoKeTrayWndClass")

	wc := wndClassExW{
		CbSize:        uint32(unsafe.Sizeof(wndClassExW{})),
		LpfnWndProc:   wndProcPtr,
		HInstance:     hInst,
		LpszClassName: clsName,
	}
	_, _, _ = procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))

	wmMsg, _, _ := procRegisterWindowMessage.Call(uintptr(unsafe.Pointer(u16Ptr("TaskbarCreated"))))
	wmTaskbar = uint32(wmMsg)

	trayHwnd, _, _ = procCreateWindowExW.Call(
		0,
		uintptr(unsafe.Pointer(clsName)),
		uintptr(unsafe.Pointer(u16Ptr("MoKeTray"))),
		0, 0, 0, 0, 0, 0, 0, hInst, 0,
	)
	addTrayIcon(trayHwnd)

	var m winMsg
	for {
		ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(ret) <= 0 {
			break
		}
		_, _, _ = procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
		_, _, _ = procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
	}
}
