package main

import (
	"fmt"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf16"
	"unsafe"
)

var (
	user32        = syscall.NewLazyDLL("user32.dll")
	procSendInput = user32.NewProc("SendInput")
	brightMu      sync.Mutex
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

func sendMouse(inputs []inputMouse) {
	if len(inputs) == 0 {
		return
	}
	procSendInput.Call(
		uintptr(len(inputs)),
		uintptr(unsafe.Pointer(&inputs[0])),
		unsafe.Sizeof(inputs[0]),
	)
}

func sendKB(inputs []inputKB) {
	if len(inputs) == 0 {
		return
	}
	procSendInput.Call(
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

// Näited: "WIN+CTRL+SHIFT+R" või makro "CTRL+C;CTRL+V"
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

const defaultConfigTxt = `# MoKe nuppude seadistusfail (muuda julgelt Notepadiga!)
# Formaat: Silt | Tüüp | Käsk | Grupp (riba1, riba2, riba3, ring)
# Tüübid: KEY (nt WIN+CTRL+SHIFT+R või makro CTRL+C;CTRL+V), TEXT (suvaline tekst), BRIGHT (10 või -10)

„ | TEXT | „ | riba1
“ | TEXT | “ | riba1
’ | TEXT | ’ | riba1
– | TEXT | – | riba1
Ctrl+↵ | KEY | CTRL+ENTER | riba1

Copy | KEY | CTRL+C | riba2
Paste | KEY | CTRL+V | riba2
Undo | KEY | CTRL+Z | riba2
Txt | KEY | WIN+SHIFT+T | riba2
Crop | KEY | WIN+CTRL+SHIFT+R | riba2

Cut | KEY | CTRL+X | riba3
Redo | KEY | CTRL+Y | riba3
ESC | KEY | ESC | riba3
Ctrl+Ins | KEY | CTRL+INS | riba3
Win+Tab | KEY | WIN+TAB | riba3

Bright+ | BRIGHT | 10 | ring
Bright- | BRIGHT | -10 | ring
F11 | KEY | F11 | ring
Print | KEY | PRINT | ring
Task | KEY | CTRL+SHIFT+ESC | ring
Pause | KEY | PAUSE | ring
Vol+ | KEY | VOL+ | ring
Vol- | KEY | VOL- | ring
Mute | KEY | MUTE | ring
Voice | KEY | WIN+H | ring
`

func ensureConfigPath() string {
	exePath, err := os.Executable()
	dir := "."
	if err == nil {
		dir = filepath.Dir(exePath)
	}
	cfgPath := filepath.Join(dir, "config.txt")
	if _, err := os.Stat(cfgPath); os.IsNotExist(err) {
		_ = os.WriteFile(cfgPath, []byte(defaultConfigTxt), 0644)
	}
	return cfgPath
}

func startConfigServer(cfgPath string) {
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

func main() {
	const udpPort = 47777
	cfgPath := ensureConfigPath()
	go startConfigServer(cfgPath)

	addr := net.UDPAddr{Port: udpPort, IP: net.IPv4zero}
	conn, err := net.ListenUDP("udp4", &addr)
	if err != nil {
		fmt.Printf("Viga pordi %d avamisel: %v\n", udpPort, err)
		fmt.Println("Vajuta Enter sulgemiseks...")
		_, _ = fmt.Scanln()
		return
	}
	defer conn.Close()

	hostname, _ := os.Hostname()
	if hostname == "" {
		hostname = "Windows-PC"
	}

	fmt.Println("==========================================")
	fmt.Printf("  MoKe Receiver tootab! (UDP %d / Config HTTP 47778)\n", udpPort)
	fmt.Println("==========================================")
	fmt.Printf("Arvuti nimi: %s\n", hostname)
	fmt.Printf("Nuppude fail: %s\n", cfgPath)
	fmt.Println("Kohalikud IP aadressid:")
	for _, ip := range getLocalIPs() {
		fmt.Printf("  -> %s\n", ip)
	}
	fmt.Println("\nKui Windowsi tulemuur kusib luba, vajuta 'Allow access'.")
	fmt.Println("Sulgemiseks vajuta Ctrl+C voi sulge aken.")

	buf := make([]byte, 4096)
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
		}
	}
}
