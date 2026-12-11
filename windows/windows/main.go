package main

import (
	"fmt"
	"net"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"syscall"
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

func sendKeyCombo(vks ...uint16) {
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

const (
	vkBack      = 0x08
	vkTab       = 0x09
	vkReturn    = 0x0D
	vkShift     = 0x10
	vkCtrl      = 0x11
	vkAlt       = 0x12
	vkEsc       = 0x1B
	vkSpace     = 0x20
	vkPgUp      = 0x21
	vkPgDn      = 0x22
	vkEnd       = 0x23
	vkHome      = 0x24
	vkLeft      = 0x25
	vkUp        = 0x26
	vkRight     = 0x27
	vkDown      = 0x28
	vkPrint     = 0x2C
	vkInsert    = 0x2D
	vkDelete    = 0x2E
	vkLWin      = 0x5B
	vkAdd       = 0x6B
	vkSubtract  = 0x6D
	vkF11       = 0x7A
	vkVolMute   = 0xAD
	vkVolDown   = 0xAE
	vkVolUp     = 0xAF
	vkPlayPause = 0xB3
)

func handleCommand(name string) {
	switch name {
	case "Z+":
		sendKeyCombo(vkCtrl, vkAdd)
	case "Z-":
		sendKeyCombo(vkCtrl, vkSubtract)
	case "W+":
		sendKeyCombo(vkLWin, vkAdd)
	case "W-":
		sendKeyCombo(vkLWin, vkSubtract)
	case "WESC":
		sendKeyCombo(vkLWin, vkEsc)
	case "BRIGHT+":
		adjustBrightness(10)
	case "BRIGHT-":
		adjustBrightness(-10)
	case "F11":
		sendKeyCombo(vkF11)
	case "UP":
		sendKeyCombo(vkUp)
	case "DOWN":
		sendKeyCombo(vkDown)
	case "LEFT":
		sendKeyCombo(vkLeft)
	case "RIGHT":
		sendKeyCombo(vkRight)
	case "SHIFT_UP":
		sendKeyCombo(vkShift, vkUp)
	case "SHIFT_DOWN":
		sendKeyCombo(vkShift, vkDown)
	case "SHIFT_LEFT":
		sendKeyCombo(vkShift, vkLeft)
	case "SHIFT_RIGHT":
		sendKeyCombo(vkShift, vkRight)
	case "ALT_LEFT":
		sendKeyCombo(vkAlt, vkLeft)
	case "ALT_RIGHT":
		sendKeyCombo(vkAlt, vkRight)
	case "VOL+":
		sendKeyCombo(vkVolUp)
	case "VOL-":
		sendKeyCombo(vkVolDown)
	case "MUTE":
		sendKeyCombo(vkVolMute)
	case "CTRL_ENTER":
		sendKeyCombo(vkCtrl, vkReturn)
	case "COPY":
		sendKeyCombo(vkCtrl, 'C')
	case "CUT":
		sendKeyCombo(vkCtrl, 'X')
	case "PASTE":
		sendKeyCombo(vkCtrl, 'V')
	case "ESC":
		sendKeyCombo(vkEsc)
	case "WINTAB":
		sendKeyCombo(vkLWin, vkTab)
	case "UNDO":
		sendKeyCombo(vkCtrl, 'Z')
	case "REDO":
		sendKeyCombo(vkCtrl, 'Y')
	case "PRINT":
		sendKeyCombo(vkPrint)
	case "TXT":
		sendKeyCombo(vkLWin, vkShift, 'T')
	case "PAUSE":
		sendKeyCombo(vkPlayPause)
	case "CROP":
		sendKeyCombo(vkLWin, vkCtrl, vkShift, 'R')
	case "CTRL_INS":
		sendKeyCombo(vkCtrl, vkInsert)
	case "TASK":
		sendKeyCombo(vkCtrl, vkShift, vkEsc)
	case "ENTER":
		sendKeyCombo(vkReturn)
	case "BACK":
		sendKeyCombo(vkBack)
	case "TAB":
		sendKeyCombo(vkTab)
	case "DEL":
		sendKeyCombo(vkDelete)
	case "SPACE":
		sendKeyCombo(vkSpace)
	case "HOME":
		sendKeyCombo(vkHome)
	case "END":
		sendKeyCombo(vkEnd)
	case "PGUP":
		sendKeyCombo(vkPgUp)
	case "PGDN":
		sendKeyCombo(vkPgDn)
	case "VOICE":
		sendKeyCombo(vkLWin, 'H')
	}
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
	const port = 47777
	addr := net.UDPAddr{Port: port, IP: net.IPv4zero}
	conn, err := net.ListenUDP("udp4", &addr)
	if err != nil {
		fmt.Printf("Viga pordi %d avamisel: %v\n", port, err)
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
	fmt.Printf("  MoKe Receiver tootab! (UDP port %d)\n", port)
	fmt.Println("==========================================")
	fmt.Printf("Arvuti nimi: %s\n", hostname)
	fmt.Println("Kohalikud IP aadressid:")
	for _, ip := range getLocalIPs() {
		fmt.Printf("  -> %s\n", ip)
	}
	fmt.Println("\nKui Windowsi tulemur küsib luba, vajuta 'Allow access'.")
	fmt.Println("Sulgemiseks vajuta Ctrl+C või sulge aken.")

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
						sendKeyCombo(vkBack)
					}
				}
			}
		case "K":
			if len(parts) >= 2 {
				handleCommand(parts[1])
			}
		}
	}
}
