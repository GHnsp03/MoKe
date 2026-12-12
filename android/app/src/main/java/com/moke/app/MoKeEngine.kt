package com.moke.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppQosSettings
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class MoKeButton(
    val label: String,
    val type: String,
    val command: String,
    val group: String,
    val keepOpen: Boolean = false
)

data class MoKePrompt(
    val title: String,
    val body: String
)

data class AppWindowItem(
    val hwnd: Long,
    val title: String,
    val proc: String,
    val active: Boolean,
    val minimized: Boolean
)

data class PinnedAppItem(
    val name: String,
    val lnk: String,
    val target: String
)

data class AppsResponse(
    val windows: List<AppWindowItem>,
    val pinned: List<PinnedAppItem>
)

object MoKeConfig {
    private const val PREFS_NAME = "moke_prefs"
    private const val KEY_CONFIG = "config_txt"
    private const val KEY_PROMPTS = "prompts_txt"
    private const val KEY_IP = "pc_ip"
    private const val KEY_HOST = "pc_host"
    private const val KEY_MODE = "transport_mode"
    private const val KEY_SENS = "sensitivity"

    const val DEFAULT_CONFIG = """# MoKe nuppude seadistusfail
# Formaat: Silt | Tüüp | Käsk | Grupp (riba1, riba2, riba3, ring) | Valikuline: KEEP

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
"""

    const val DEFAULT_PROMPTS = """# MoKe korduvad tekstid / AI promptid
# Pane iga pealkiri nurksulgudesse [Pealkiri] ja järgnevatele ridadele tekst ise.

[AI: Kokkuvõte eesti keeles]
Tee sellest tekstist lühike ja selge kokkuvõte 5 punktina eesti keeles:

[AI: Paranda sõnastust]
Paranda järgneva teksti õigekiri ja tee sõnastus sujuvamaks, säilitades algse mõtte:

[Kiri: Tänan vastuse eest]
Tere!

Tänan kiire vastuse eest. Vaatan materjalid üle ja annan esimesel võimalusel märku.

Parimate soovidega
"""

    fun loadConfigText(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_CONFIG, DEFAULT_CONFIG) ?: DEFAULT_CONFIG
    }

    fun saveConfigText(ctx: Context, text: String) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG, text).apply()
    }

    fun loadPromptsText(ctx: Context): String {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PROMPTS, DEFAULT_PROMPTS) ?: DEFAULT_PROMPTS
    }

    fun savePromptsText(ctx: Context, text: String) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PROMPTS, text).apply()
    }

    fun parseButtons(raw: String): List<MoKeButton> {
        val list = mutableListOf<MoKeButton>()
        for (line in raw.lines()) {
            val t = line.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val parts = t.split("|")
            if (parts.size >= 3) {
                val label = parts[0].trim()
                val type = parts[1].trim().uppercase()
                val cmd = parts[2].trim()
                val group = if (parts.size >= 4) parts[3].trim().lowercase() else "riba1"
                val keep = if (parts.size >= 5) parts[4].trim().equals("KEEP", ignoreCase = true) else false
                if (label.isNotEmpty() && cmd.isNotEmpty()) {
                    list.add(MoKeButton(label, type, cmd, group, keep))
                }
            }
        }
        return list
    }

    fun parsePrompts(raw: String): List<MoKePrompt> {
        val list = mutableListOf<MoKePrompt>()
        var currentTitle: String? = null
        val sb = StringBuilder()

        fun flush() {
            val title = currentTitle ?: return
            val body = sb.toString().trim()
            if (title.isNotEmpty() && body.isNotEmpty()) {
                list.add(MoKePrompt(title, body))
            }
        }

        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (currentTitle == null && (trimmed.isEmpty() || trimmed.startsWith("#"))) continue
            if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
                flush()
                currentTitle = trimmed.substring(1, trimmed.length - 1).trim()
                sb.clear()
            } else if (currentTitle != null) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        flush()
        return list.sortedBy { it.title.lowercase() }
    }

    fun getSavedIp(ctx: Context): String =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_IP, "") ?: ""

    fun getSavedHost(ctx: Context): String =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_HOST, "") ?: ""

    fun saveTarget(ctx: Context, ip: String, host: String) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_IP, ip).putString(KEY_HOST, host).apply()
    }

    fun getMode(ctx: Context): String =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_MODE, "UDP") ?: "UDP"

    fun saveMode(ctx: Context, mode: String) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, mode).apply()
    }

    fun getSensitivity(ctx: Context): Float =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getFloat(KEY_SENS, 1.4f)

    fun saveSensitivity(ctx: Context, v: Float) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putFloat(KEY_SENS, v).apply()
    }
}

class MoKeEngine(private val context: Context) {

    interface StatusListener {
        fun onStatusChanged(text: String, connected: Boolean)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    var statusListener: StatusListener? = null

    @Volatile
    var useBluetooth: Boolean = false
        private set

    @Volatile
    var targetIp: String = ""
        private set

    @Volatile
    var targetHost: String = ""
        private set

    private val udpPort = 47777
    private var udpSocket: DatagramSocket? = null

    private val pendingDx = AtomicInteger(0)
    private val pendingDy = AtomicInteger(0)
    private val pendingWheel = AtomicInteger(0)
    private val pendingHWheel = AtomicInteger(0)
    private val buttonMask = AtomicInteger(0)
    private val buttonDirty = AtomicBoolean(false)
    private val discreteQueue = ConcurrentLinkedQueue<() -> Unit>()
    private val running = AtomicBoolean(true)

    private var btAdapter: BluetoothAdapter? = null
    private var btHid: BluetoothHidDevice? = null
    private var btConnectedDevice: BluetoothDevice? = null
    private var btRegistered = false

    private val senderThread = Thread({
        while (running.get()) {
            var didWork = false

            while (true) {
                val task = discreteQueue.poll() ?: break
                try {
                    task()
                } catch (_: Throwable) {
                }
                didWork = true
            }

            val dx = pendingDx.getAndSet(0)
            val dy = pendingDy.getAndSet(0)
            val w = pendingWheel.getAndSet(0)
            val hw = pendingHWheel.getAndSet(0)
            val maskChanged = buttonDirty.getAndSet(false)

            if (dx != 0 || dy != 0 || w != 0 || hw != 0 || maskChanged) {
                if (useBluetooth) {
                    sendBtMouseFrame(buttonMask.get(), dx, dy, w, hw)
                } else {
                    if (dx != 0 || dy != 0) sendUdpRaw("M $dx $dy")
                    if (w != 0) sendUdpRaw("W $w")
                    if (hw != 0) sendUdpRaw("H $hw")
                }
                didWork = true
            }

            try {
                Thread.sleep(if (didWork) 12L else 10L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }, "MoKeSender")

    init {
        targetIp = MoKeConfig.getSavedIp(context)
        targetHost = MoKeConfig.getSavedHost(context)
        useBluetooth = MoKeConfig.getMode(context) == "BT"
        try {
            udpSocket = DatagramSocket()
        } catch (_: Throwable) {
        }
        senderThread.isDaemon = true
        senderThread.start()
        notifyStatus()
    }

    fun destroy() {
        running.set(false)
        senderThread.interrupt()
        try {
            udpSocket?.close()
        } catch (_: Throwable) {
        }
        unregisterBt()
    }

    fun setTransportMode(bt: Boolean) {
        useBluetooth = bt
        MoKeConfig.saveMode(context, if (bt) "BT" else "UDP")
        if (bt) {
            initBtIfNeeded()
        }
        notifyStatus()
    }

    fun setUdpTarget(ip: String, host: String) {
        targetIp = ip.trim()
        targetHost = host.trim()
        MoKeConfig.saveTarget(context, targetIp, targetHost)
        notifyStatus()
    }

    fun notifyStatus() {
        val text: String
        val ok: Boolean
        if (useBluetooth) {
            val dev = btConnectedDevice
            if (dev != null) {
                text = "BT: ${safeDeviceName(dev)}"
                ok = true
            } else if (btRegistered) {
                text = "BT: ootan arvutit..."
                ok = false
            } else {
                text = "BT: pole ühendatud"
                ok = false
            }
        } else {
            if (targetIp.isNotEmpty()) {
                val label = if (targetHost.isNotEmpty()) "$targetHost ($targetIp)" else targetIp
                text = "Wi-Fi: $label"
                ok = true
            } else {
                text = "Wi-Fi: vali arvuti"
                ok = false
            }
        }
        mainHandler.post { statusListener?.onStatusChanged(text, ok) }
    }

    // --- Hiire ja klaviatuuri avalikud meetodid ---

    fun moveMouse(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        pendingDx.addAndGet(dx)
        pendingDy.addAndGet(dy)
    }

    fun scrollVertical(delta: Int) {
        if (delta == 0) return
        pendingWheel.addAndGet(delta)
    }

    fun scrollHorizontal(delta: Int) {
        if (delta == 0) return
        pendingHWheel.addAndGet(delta)
    }

    fun mouseButton(btn: String, state: String) {
        val bit = when (btn) {
            "L" -> 1
            "R" -> 2
            "M" -> 4
            else -> 0
        }
        if (useBluetooth) {
            when (state) {
                "D" -> {
                    buttonMask.set(buttonMask.get() or bit)
                    buttonDirty.set(true)
                }
                "U" -> {
                    buttonMask.set(buttonMask.get() and bit.inv())
                    buttonDirty.set(true)
                }
                "T" -> {
                    discreteQueue.add {
                        sendBtMouseFrame(buttonMask.get() or bit, 0, 0, 0, 0)
                        Thread.sleep(15)
                        sendBtMouseFrame(buttonMask.get() and bit.inv(), 0, 0, 0, 0)
                    }
                }
            }
        } else {
            discreteQueue.add { sendUdpRaw("C $btn $state") }
        }
    }

    fun sendButton(btn: MoKeButton) {
        when (btn.type) {
            "TEXT" -> sendText(btn.command)
            "KEY" -> sendKeyCombo(btn.command)
            "BRIGHT" -> {
                if (!useBluetooth) {
                    discreteQueue.add { sendUdpRaw("BRIGHT ${btn.command}") }
                }
            }
        }
    }

    fun sendKeyCombo(spec: String) {
        discreteQueue.add {
            if (useBluetooth) {
                sendBtKeySpec(spec)
            } else {
                sendUdpRaw("K $spec")
            }
        }
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        discreteQueue.add {
            if (useBluetooth) {
                sendBtText(text)
            } else {
                sendUdpRaw("T $text")
            }
        }
    }

    fun sendBackspaces(count: Int) {
        if (count <= 0) return
        discreteQueue.add {
            if (useBluetooth) {
                repeat(count.coerceAtMost(100)) {
                    sendBtSingleKey(0, 0x2A)
                }
            } else {
                sendUdpRaw("B $count")
            }
        }
    }

    fun tileWindow(mode: String) {
        if (!useBluetooth) {
            discreteQueue.add { sendUdpRaw("TILE $mode") }
        }
    }

    fun pasteLongText(text: String, onDone: (Result<Unit>) -> Unit) {
        if (useBluetooth) {
            sendText(text)
            onDone(Result.success(Unit))
            return
        }
        val ip = targetIp
        if (ip.isEmpty()) {
            onDone(Result.failure(IllegalStateException("Arvuti pole ühendatud")))
            return
        }
        Thread {
            try {
                val url = URL("http://$ip:47778/paste")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 2500
                conn.readTimeout = 2500
                conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                conn.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code != 200) throw RuntimeException("HTTP $code")
                mainHandler.post { onDone(Result.success(Unit)) }
            } catch (e: Throwable) {
                mainHandler.post { onDone(Result.failure(e)) }
            }
        }.start()
    }

    // --- Wi-Fi UDP ja HTTP päringud ---

    private fun sendUdpRaw(msg: String) {
        val ip = targetIp
        if (ip.isEmpty()) return
        try {
            var sock = udpSocket
            if (sock == null || sock.isClosed) {
                sock = DatagramSocket()
                udpSocket = sock
            }
            val bytes = msg.toByteArray(Charsets.UTF_8)
            val addr = InetAddress.getByName(ip)
            sock.send(DatagramPacket(bytes, bytes.size, addr, udpPort))
        } catch (_: Throwable) {
            try {
                udpSocket?.close()
            } catch (_: Throwable) {
            }
            udpSocket = null
        }
    }

    fun discoverPcs(onResult: (List<Pair<String, String>>) -> Unit) {
        Thread {
            val found = linkedMapOf<String, String>()
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket()
                sock.broadcast = true
                sock.soTimeout = 1200

                val payload = "MOKE_DISCOVER".toByteArray(Charsets.UTF_8)
                val targets = mutableSetOf<InetAddress>()
                targets.add(InetAddress.getByName("255.255.255.255"))

                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ia in iface.interfaceAddresses) {
                        ia.broadcast?.let { targets.add(it) }
                    }
                }

                for (t in targets) {
                    try {
                        sock.send(DatagramPacket(payload, payload.size, t, udpPort))
                    } catch (_: Throwable) {
                    }
                }

                val buf = ByteArray(1024)
                val end = System.currentTimeMillis() + 1300
                while (System.currentTimeMillis() < end) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val resp = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        if (resp.startsWith("MOKE_HERE ")) {
                            val host = resp.removePrefix("MOKE_HERE ").trim()
                            val ip = pkt.address.hostAddress ?: continue
                            found[ip] = host
                        }
                    } catch (_: Throwable) {
                        break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    sock?.close()
                } catch (_: Throwable) {
                }
            }
            val list = found.entries.map { it.key to it.value }
            mainHandler.post { onResult(list) }
        }.start()
    }

    fun fetchTextFromPc(endpoint: String, onDone: (Result<String>) -> Unit) {
        val ip = targetIp
        if (ip.isEmpty()) {
            onDone(Result.failure(IllegalStateException("Vali kõigepealt arvuti IP")))
            return
        }
        Thread {
            try {
                val url = URL("http://$ip:47778/$endpoint")
                val conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 3000
                val code = conn.responseCode
                if (code != 200) {
                    throw RuntimeException("HTTP $code")
                }
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                mainHandler.post { onDone(Result.success(text)) }
            } catch (e: Throwable) {
                mainHandler.post { onDone(Result.failure(e)) }
            }
        }.start()
    }

    fun fetchApps(refresh: Boolean = false, onDone: (Result<AppsResponse>) -> Unit) {
        val endpoint = if (refresh) "apps?refresh=1" else "apps"
        fetchTextFromPc(endpoint) { res ->
            res.onSuccess { jsonStr ->
                try {
                    val root = JSONObject(jsonStr)
                    val winsJson = root.optJSONArray("windows")
                    val wins = mutableListOf<AppWindowItem>()
                    if (winsJson != null) {
                        for (i in 0 until winsJson.length()) {
                            val o = winsJson.getJSONObject(i)
                            wins.add(
                                AppWindowItem(
                                    hwnd = o.optLong("hwnd"),
                                    title = o.optString("title"),
                                    proc = o.optString("proc"),
                                    active = o.optBoolean("active"),
                                    minimized = o.optBoolean("minimized")
                                )
                            )
                        }
                    }
                    val pinJson = root.optJSONArray("pinned")
                    val pinned = mutableListOf<PinnedAppItem>()
                    if (pinJson != null) {
                        for (i in 0 until pinJson.length()) {
                            val o = pinJson.getJSONObject(i)
                            pinned.add(
                                PinnedAppItem(
                                    name = o.optString("name"),
                                    lnk = o.optString("lnk"),
                                    target = o.optString("target")
                                )
                            )
                        }
                    }
                    onDone(Result.success(AppsResponse(wins, pinned)))
                } catch (e: Throwable) {
                    onDone(Result.failure(e))
                }
            }.onFailure {
                onDone(Result.failure(it))
            }
        }
    }

    fun triggerAppAction(hwnd: Long = 0L, lnk: String = "", target: String = "", onDone: (() -> Unit)? = null) {
        val ip = targetIp
        if (ip.isEmpty()) return
        Thread {
            try {
                val obj = JSONObject().apply {
                    put("hwnd", hwnd)
                    put("lnk", lnk)
                    put("target", target)
                }
                val url = URL("http://$ip:47778/app-action")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 2500
                conn.readTimeout = 2500
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(obj.toString().toByteArray(Charsets.UTF_8)) }
                conn.responseCode
            } catch (_: Throwable) {
            }
            if (onDone != null) {
                mainHandler.post { onDone() }
            }
        }.start()
    }

    // --- Bluetooth HID (tagavaravariant koos QoS-iga) ---

    fun hasBtPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        if (!hasBtPermission()) return emptyList()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        return adapter.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun safeDeviceName(dev: BluetoothDevice): String {
        return if (hasBtPermission()) dev.name ?: dev.address else dev.address
    }

    @SuppressLint("MissingPermission")
    fun initBtIfNeeded() {
        if (!hasBtPermission()) {
            notifyStatus()
            return
        }
        if (btHid != null) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        btAdapter = adapter
        adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    btHid = proxy as BluetoothHidDevice
                    registerBtApp()
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    btHid = null
                    btRegistered = false
                    btConnectedDevice = null
                    notifyStatus()
                }
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    @SuppressLint("MissingPermission")
    private fun registerBtApp() {
        val hid = btHid ?: return
        if (!hasBtPermission()) return
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "MoKe",
            "Fold 6 Trackpad & Keyboard",
            "MoKe",
            BluetoothHidDevice.SUBCLASS1_COMBO,
            HID_DESCRIPTOR
        )
        val qos = BluetoothHidDeviceAppQosSettings(
            BluetoothHidDeviceAppQosSettings.SERVICE_GUARANTEED,
            800, 9, 0, 10000, BluetoothHidDeviceAppQosSettings.MAX
        )
        hid.registerApp(sdp, null, qos, Executors.newSingleThreadExecutor(), object : BluetoothHidDevice.Callback() {
            override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
                btRegistered = registered
                if (registered && pluggedDevice != null) {
                    btConnectedDevice = pluggedDevice
                }
                notifyStatus()
            }

            override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    btConnectedDevice = device
                } else if (state == BluetoothProfile.STATE_DISCONNECTED && device == btConnectedDevice) {
                    btConnectedDevice = null
                }
                notifyStatus()
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun connectBtDevice(device: BluetoothDevice) {
        if (!hasBtPermission()) return
        initBtIfNeeded()
        btHid?.connect(device)
    }

    @SuppressLint("MissingPermission")
    private fun unregisterBt() {
        if (!hasBtPermission()) return
        try {
            btHid?.unregisterApp()
            btAdapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, btHid)
        } catch (_: Throwable) {
        }
        btHid = null
        btRegistered = false
        btConnectedDevice = null
    }

    @SuppressLint("MissingPermission")
    private fun sendBtMouseFrame(buttons: Int, dx: Int, dy: Int, wheel: Int, hwheel: Int) {
        val hid = btHid ?: return
        val dev = btConnectedDevice ?: return
        if (!hasBtPermission()) return

        var rx = dx
        var ry = dy
        var rw = wheel / 120
        if (wheel != 0 && rw == 0) rw = if (wheel > 0) 1 else -1
        var rhw = hwheel / 120
        if (hwheel != 0 && rhw == 0) rhw = if (hwheel > 0) 1 else -1

        do {
            val sx = rx.coerceIn(-127, 127)
            val sy = ry.coerceIn(-127, 127)
            val sw = rw.coerceIn(-127, 127)
            val shw = rhw.coerceIn(-127, 127)
            val report = byteArrayOf(
                buttons.toByte(),
                sx.toByte(),
                sy.toByte(),
                sw.toByte(),
                shw.toByte()
            )
            hid.sendReport(dev, 1, report)
            rx -= sx
            ry -= sy
            rw -= sw
            rhw -= shw
        } while (rx != 0 || ry != 0 || rw != 0 || rhw != 0)
    }

    @SuppressLint("MissingPermission")
    private fun sendBtSingleKey(mod: Int, hidCode: Int) {
        val hid = btHid ?: return
        val dev = btConnectedDevice ?: return
        if (!hasBtPermission()) return
        hid.sendReport(dev, 2, byteArrayOf(mod.toByte(), 0, hidCode.toByte(), 0, 0, 0, 0, 0))
        Thread.sleep(10)
        hid.sendReport(dev, 2, ByteArray(8))
    }

    @SuppressLint("MissingPermission")
    private fun sendBtConsumer(mask: Int) {
        val hid = btHid ?: return
        val dev = btConnectedDevice ?: return
        if (!hasBtPermission()) return
        hid.sendReport(dev, 3, byteArrayOf(mask.toByte()))
        Thread.sleep(15)
        hid.sendReport(dev, 3, byteArrayOf(0))
    }

    private fun sendBtKeySpec(spec: String) {
        for (step in spec.split(";")) {
            val s = step.trim().uppercase()
            if (s.isEmpty()) continue
            if (s.startsWith("WAIT:")) {
                val ms = s.removePrefix("WAIT:").toLongOrNull() ?: 0L
                if (ms in 1..5000) Thread.sleep(ms)
                continue
            }
            when (s) {
                "VOL+", "VOLUP" -> { sendBtConsumer(1); continue }
                "VOL-", "VOLDOWN" -> { sendBtConsumer(2); continue }
                "MUTE" -> { sendBtConsumer(4); continue }
                "PAUSE", "PLAY" -> { sendBtConsumer(8); continue }
            }
            var mod = 0
            var key = 0
            for (tok in s.split("+")) {
                when (tok.trim()) {
                    "CTRL", "CONTROL" -> mod = mod or 0x01
                    "SHIFT" -> mod = mod or 0x02
                    "ALT" -> mod = mod or 0x04
                    "WIN", "LWIN" -> mod = mod or 0x08
                    else -> key = tokenToHidCode(tok.trim())
                }
            }
            if (key != 0) {
                sendBtSingleKey(mod, key)
                Thread.sleep(15)
            }
        }
    }

    private fun sendBtText(text: String) {
        for (ch in text) {
            when (ch) {
                in 'a'..'z' -> sendBtSingleKey(0, 0x04 + (ch - 'a'))
                in 'A'..'Z' -> sendBtSingleKey(0x02, 0x04 + (ch - 'A'))
                in '1'..'9' -> sendBtSingleKey(0, 0x1E + (ch - '1'))
                '0' -> sendBtSingleKey(0, 0x27)
                ' ' -> sendBtSingleKey(0, 0x2C)
                '\n' -> sendBtSingleKey(0, 0x28)
                '\t' -> sendBtSingleKey(0, 0x2B)
                '.' -> sendBtSingleKey(0, 0x37)
                ',' -> sendBtSingleKey(0, 0x36)
                '-', '–' -> sendBtSingleKey(0, 0x56)
                '+' -> sendBtSingleKey(0, 0x57)
            }
        }
    }

    private fun tokenToHidCode(t: String): Int {
        if (t.length == 1) {
            val c = t[0]
            if (c in 'A'..'Z') return 0x04 + (c - 'A')
            if (c in '1'..'9') return 0x1E + (c - '1')
            if (c == '0') return 0x27
        }
        return when (t) {
            "ENTER", "RETURN" -> 0x28
            "ESC", "ESCAPE" -> 0x29
            "BACK", "BACKSPACE" -> 0x2A
            "TAB" -> 0x2B
            "SPACE" -> 0x2C
            "F1" -> 0x3A; "F2" -> 0x3B; "F3" -> 0x3C; "F4" -> 0x3D
            "F5" -> 0x3E; "F6" -> 0x3F; "F7" -> 0x40; "F8" -> 0x41
            "F9" -> 0x42; "F10" -> 0x43; "F11" -> 0x44; "F12" -> 0x45
            "PRINT", "PRINTSCREEN" -> 0x46
            "INS", "INSERT" -> 0x49
            "HOME" -> 0x4A
            "PGUP", "PAGEUP" -> 0x4B
            "DEL", "DELETE" -> 0x4C
            "END" -> 0x4D
            "PGDN", "PAGEDOWN" -> 0x4E
            "RIGHT" -> 0x4F
            "LEFT" -> 0x50
            "DOWN" -> 0x51
            "UP" -> 0x52
            "SUB", "MINUS" -> 0x56
            "ADD", "PLUS" -> 0x57
            else -> 0
        }
    }

    companion object {
        private val HID_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x01, 0x09, 0x01, 0xA1.toByte(), 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x03,
            0x15, 0x00, 0x25, 0x01, 0x95.toByte(), 0x03, 0x75, 0x01, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x05, 0x81.toByte(), 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38,
            0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x03, 0x81.toByte(), 0x06,
            0x05, 0x0C, 0x0A, 0x38, 0x02,
            0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x06,
            0xC0.toByte(), 0xC0.toByte(),

            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x02,
            0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(),
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x03,
            0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x73,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x73, 0x81.toByte(), 0x00,
            0xC0.toByte(),

            0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x03,
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x04,
            0x09, 0xE9.toByte(), 0x09, 0xEA.toByte(), 0x09, 0xE2.toByte(), 0x09, 0xCD.toByte(),
            0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x04, 0x81.toByte(), 0x03,
            0xC0.toByte()
        )
    }
}
