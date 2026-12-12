package com.moke.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity(), MoKeEngine.StatusListener {

    private lateinit var engine: MoKeEngine
    private lateinit var trackpad: TrackpadView
    private lateinit var dpad: DPadView
    private lateinit var ringOverlay: ActionsRingOverlay

    private lateinit var statusBtn: TextView
    private lateinit var zoomModeBtn: TextView
    private lateinit var dpadToggleBtn: TextView
    private lateinit var tabRow: LinearLayout
    private lateinit var buttonBar: LinearLayout
    private lateinit var kbInput: EditText

    private var allButtons: List<MoKeButton> = emptyList()
    private var barGroups: List<String> = emptyList()
    private var activeGroup: String = "riba1"
    private var dpadVisible: Boolean = true
    private var kbOpen: Boolean = false

    private var lastSyncedText: String = " "
    private var ignoreTextChange: Boolean = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val density by lazy { resources.displayMetrics.density }
    private fun dp(v: Int): Int = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        engine = MoKeEngine(this)
        engine.statusListener = this

        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.parseColor("#08141B")
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.parseColor("#08141B")
        }

        val rootFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#08141B"))
        }

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        rootFrame.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
                WindowInsets.CONSUMED
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
                @Suppress("DEPRECATION")
                insets.consumeSystemWindowInsets()
            }
        }

        // 1. Ülemine tööriistariba (puhas: Olek + Z±/Keri + Nooled + Seaded)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            )
        }

        statusBtn = makePill("Ühendan...", "#153243", "#7DD3FC", 12f).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                marginEnd = dp(5)
            }
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener { showConnectionDialog() }
        }

        zoomModeBtn = makePill("Z±", "#1D4ED8", "#FFFFFF", 12f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(34)).apply { marginEnd = dp(4) }
            setOnClickListener {
                trackpad.rightEdgeZoomMode = !trackpad.rightEdgeZoomMode
                if (trackpad.rightEdgeZoomMode) {
                    trackpad.stopAutoScroll()
                }
                trackpad.invalidate()
                text = if (trackpad.rightEdgeZoomMode) "Z±" else "Keri"
                setBackgroundDrawableSafe(if (trackpad.rightEdgeZoomMode) "#1D4ED8" else "#0F766E")
            }
        }

        dpadToggleBtn = makePill("Nooled", "#1D4ED8", "#FFFFFF", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(34)).apply { marginEnd = dp(4) }
            setOnClickListener {
                dpadVisible = !dpadVisible
                dpad.visibility = if (dpadVisible) View.VISIBLE else View.GONE
                setBackgroundDrawableSafe(if (dpadVisible) "#1D4ED8" else "#153243")
            }
        }

        val cfgBtn = makePill("⚙", "#153243", "#FFFFFF", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(34))
            setOnClickListener { showConfigDialog() }
        }

        topBar.addView(statusBtn)
        topBar.addView(zoomModeBtn)
        topBar.addView(dpadToggleBtn)
        topBar.addView(cfgBtn)
        mainCol.addView(topBar)

        // 2. Keskosa: Inertsiga Trackpad + vabakäiguga kerimisserv
        trackpad = TrackpadView(this, engine).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            }
        }
        mainCol.addView(trackpad)

        // 3. Kerge Vasak / Kesk / Parem klikiriba
        val clickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(30)
            ).apply { bottomMargin = dp(5) }
        }
        val leftClickBtn = makePill("Vasak", "#132D3C", "#CBD5E1", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(4) }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                engine.mouseButton("L", "T")
            }
        }
        val midClickBtn = makePill("Kesk", "#132D3C", "#CBD5E1", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.7f).apply { marginEnd = dp(4) }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                engine.mouseButton("M", "T")
            }
        }
        val rightClickBtn = makePill("Parem", "#132D3C", "#CBD5E1", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                engine.mouseButton("R", "T")
            }
        }
        clickRow.addView(leftClickBtn)
        clickRow.addView(midClickBtn)
        clickRow.addView(rightClickBtn)
        mainCol.addView(clickRow)

        // 4. Kokkuklapitav D-Pad noolte paneel
        dpad = DPadView(this, engine).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(82)
            ).apply { bottomMargin = dp(5) }
        }
        mainCol.addView(dpad)

        // 5. Alumine 6-nupuline vaheleherida: Eesti | Töö | Redig | Ring | Txt | Äpid
        tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(30)
            ).apply { bottomMargin = dp(4) }
        }
        mainCol.addView(tabRow)

        val btnScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44)
            ).apply { bottomMargin = dp(6) }
        }
        buttonBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        btnScroll.addView(buttonBar)
        mainCol.addView(btnScroll)

        // 6. Alumine Gboardi sild
        val kbRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(42)
            )
        }

        val kbToggleBtn = makePill("KB", "#1D4ED8", "#FFFFFF", 12f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(38)).apply { marginEnd = dp(5) }
            setOnClickListener { toggleKeyboard() }
        }

        kbInput = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(5) }
            setBackgroundDrawableSafe("#102531")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            hint = "Gboard..."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), 0, dp(10), 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setText(" ")
            setSelection(1)
        }
        setupKeyboardBridge()

        val enterBtn = makePill("↵", "#153243", "#FFFFFF", 15f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(38)).apply { marginEnd = dp(4) }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                engine.sendKeyCombo("ENTER")
                resetKbInput()
            }
        }

        val voiceBtn = makePill("🎙", "#153243", "#FFFFFF", 14f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(38))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                engine.sendKeyCombo("WIN+H")
            }
        }

        kbRow.addView(kbToggleBtn)
        kbRow.addView(kbInput)
        kbRow.addView(enterBtn)
        kbRow.addView(voiceBtn)
        mainCol.addView(kbRow)

        rootFrame.addView(mainCol)

        ringOverlay = ActionsRingOverlay(
            this,
            onSelect = { btn ->
                if (!btn.keepOpen) {
                    ringOverlay.visibility = View.GONE
                }
                engine.sendButton(btn)
            },
            onClose = {
                ringOverlay.visibility = View.GONE
            }
        ).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        rootFrame.addView(ringOverlay)

        setContentView(rootFrame)

        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
        }

        reloadButtonsFromConfig()
        engine.notifyStatus()

        if (!engine.useBluetooth && engine.targetIp.isEmpty()) {
            engine.discoverPcs { list ->
                if (list.isNotEmpty()) {
                    val (ip, host) = list.first()
                    engine.setUdpTarget(ip, host)
                }
            }
        } else if (engine.useBluetooth) {
            ensureBtAndInit()
        }
    }

    override fun onDestroy() {
        engine.destroy()
        super.onDestroy()
    }

    override fun onStatusChanged(text: String, connected: Boolean) {
        statusBtn.text = text
        statusBtn.setBackgroundDrawableSafe(if (connected) "#113A2F" else "#3B1D26")
        statusBtn.setTextColor(Color.parseColor(if (connected) "#6EE7B7" else "#FDA4AF"))
    }

    // --- Gboardi sild ---

    private fun setupKeyboardBridge() {
        kbInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                engine.sendKeyCombo("ENTER")
                resetKbInput()
                true
            } else {
                false
            }
        }

        kbInput.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                engine.sendKeyCombo("ENTER")
                resetKbInput()
                return@setOnKeyListener true
            }
            false
        }

        kbInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (ignoreTextChange || s == null) return
                val curr = s.toString()

                if (curr.contains('\n')) {
                    val clean = curr.replace("\n", "")
                    diffAndSend(lastSyncedText, clean)
                    engine.sendKeyCombo("ENTER")
                    resetKbInput()
                    return
                }

                if (curr.isEmpty()) {
                    engine.sendBackspaces(1)
                    resetKbInput()
                    return
                }

                diffAndSend(lastSyncedText, curr)
                lastSyncedText = curr

                if (curr.length > 50 && curr.endsWith(" ")) {
                    ignoreTextChange = true
                    s.replace(0, s.length - 1, "")
                    lastSyncedText = " "
                    ignoreTextChange = false
                }
            }
        })
    }

    private fun diffAndSend(oldStr: String, newStr: String) {
        val minLen = minOf(oldStr.length, newStr.length)
        var prefix = 0
        while (prefix < minLen && oldStr[prefix] == newStr[prefix]) {
            prefix++
        }
        val toDelete = oldStr.length - prefix
        if (toDelete > 0) {
            engine.sendBackspaces(toDelete)
        }
        if (prefix < newStr.length) {
            engine.sendText(newStr.substring(prefix))
        }
    }

    private fun resetKbInput() {
        ignoreTextChange = true
        kbInput.setText(" ")
        kbInput.setSelection(1)
        lastSyncedText = " "
        ignoreTextChange = false
    }

    private fun toggleKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (kbOpen) {
            imm.hideSoftInputFromWindow(kbInput.windowToken, 0)
            kbOpen = false
        } else {
            kbInput.requestFocus()
            imm.showSoftInput(kbInput, InputMethodManager.SHOW_IMPLICIT)
            kbOpen = true
        }
    }

    // --- Dünaamilised nupud ja alumine 6-nupuline vaheleherida ---

    private fun reloadButtonsFromConfig() {
        val raw = MoKeConfig.loadConfigText(this)
        allButtons = MoKeConfig.parseButtons(raw)
        barGroups = allButtons
            .map { it.group }
            .filter { it != "ring" }
            .distinct()
            .ifEmpty { listOf("riba1") }

        if (activeGroup !in barGroups) {
            activeGroup = barGroups.first()
        }
        renderTabs()
        renderButtonBar()
    }

    private fun renderTabs() {
        tabRow.removeAllViews()
        for (grp in barGroups) {
            val selected = grp == activeGroup
            val label = when (grp) {
                "riba1" -> "Eesti"
                "riba2" -> "Töö"
                "riba3" -> "Redig"
                else -> grp
            }
            val tab = makePill(label, if (selected) "#1E40AF" else "#102531", "#E2E8F0", 11f).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(3)
                }
                setOnClickListener {
                    activeGroup = grp
                    renderTabs()
                    renderButtonBar()
                }
            }
            tabRow.addView(tab)
        }

        val ringTab = makePill("Ring", "#153243", "#7DD3FC", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.9f).apply {
                marginEnd = dp(3)
            }
            setOnClickListener { openActionsRing() }
        }
        tabRow.addView(ringTab)

        val txtTab = makePill("Txt", "#153243", "#FCD34D", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.85f).apply {
                marginEnd = dp(3)
            }
            setOnClickListener { showPromptsDialog() }
        }
        tabRow.addView(txtTab)

        val appsTab = makePill("Äpid", "#153243", "#6EE7B7", 11f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.9f)
            setOnClickListener { showAppsDialog() }
        }
        tabRow.addView(appsTab)
    }

    private fun renderButtonBar() {
        buttonBar.removeAllViews()
        val items = allButtons.filter { it.group == activeGroup }
        for (btnData in items) {
            val lp = if (items.size <= 5) {
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(4)
                }
            } else {
                LinearLayout.LayoutParams(dp(68), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                    marginEnd = dp(5)
                }
            }
            val b = makePill(btnData.label, "#18374A", "#FFFFFF", 13f).apply {
                layoutParams = lp
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    engine.sendButton(btnData)
                }
            }
            buttonBar.addView(b)
        }
    }

    private fun openActionsRing() {
        val ringItems = allButtons.filter { it.group == "ring" }
        if (ringItems.isEmpty()) {
            Toast.makeText(this, "Ringmenüüs pole ühtegi nuppu (grupp: ring)", Toast.LENGTH_SHORT).show()
            return
        }
        ringOverlay.buttons = ringItems
        ringOverlay.visibility = View.VISIBLE
        ringOverlay.invalidate()
    }

    // --- Ring2: Pikad korduvad tekstid / AI promptid ---

    private fun showPromptsDialog() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val searchBox = EditText(this).apply {
            hint = "Otsi pealkirja..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setSingleLine(true)
        }
        root.addView(searchBox)

        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(320)
            )
        }
        val listCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        listScroll.addView(listCol)
        root.addView(listScroll)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Tekstid ja promptid (A–Ü)")
            .setView(root)
            .setNeutralButton("Muuda / Tõmba", null)
            .setNegativeButton("Sulge", null)
            .create()

        fun populateList(query: String) {
            listCol.removeAllViews()
            val prompts = MoKeConfig.parsePrompts(MoKeConfig.loadPromptsText(this))
                .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }

            if (prompts.isEmpty()) {
                val empty = TextView(this).apply {
                    text = "Ühtegi teksti ei leitud."
                    setTextColor(Color.LTGRAY)
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                }
                listCol.addView(empty)
                return
            }

            for (p in prompts) {
                val item = makePill(p.title, "#153243", "#FFFFFF", 13f).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        engine.pasteLongText(p.body) { res ->
                            res.onFailure { err ->
                                Toast.makeText(this@MainActivity, "Viga: ${err.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        dialog.dismiss()
                    }
                }
                listCol.addView(item)
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                populateList(s?.toString() ?: "")
            }
        })

        populateList("")
        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            dialog.dismiss()
            showPromptsEditorDialog()
        }
    }

    private fun showPromptsEditorDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val edit = EditText(this).apply {
            setText(MoKeConfig.loadPromptsText(this@MainActivity))
            setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#0F172A"))
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minLines = 12
        }
        box.addView(edit)

        val pullBtn = Button(this).apply {
            text = "Tõmba prompts.txt arvutist (Wi-Fi)"
            setOnClickListener {
                engine.fetchTextFromPc("prompts.txt") { res ->
                    res.onSuccess { txt ->
                        edit.setText(txt)
                        Toast.makeText(this@MainActivity, "Laetud! Vajuta Salvesta.", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, "Viga: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        box.addView(pullBtn)
        scroll.addView(box)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Muuda tekste (prompts.txt)")
            .setView(scroll)
            .setPositiveButton("Salvesta") { _, _ ->
                MoKeConfig.savePromptsText(this, edit.text.toString())
                showPromptsDialog()
            }
            .setNegativeButton("Loobu", null)
            .show()
    }

    // --- Ring3: Lahtised aknad, Taskbari äpid ja Landscape/Portrait akende paigutus ---

    private fun showAppsDialog() {
        if (engine.useBluetooth || engine.targetIp.isEmpty()) {
            Toast.makeText(this, "Äppide ja akende juhtimine töötab Wi-Fi UDP ühendusega.", Toast.LENGTH_SHORT).show()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        // Nutikas akende paigutus: töötab aktiivse akna ekraani suuna järgi (Landscape vs Portrait)
        val tileLabel = TextView(this).apply {
            text = "Aktiivse akna paigutus (tunnistab ekraani suunda):"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, 0, 0, dp(4))
        }
        root.addView(tileLabel)

        val tileRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(38)
            ).apply { bottomMargin = dp(10) }
        }
        val tileItems = listOf(
            "Pool 1" to "HALF1",
            "Pool 2" to "HALF2",
            "Täis" to "FULL",
            "Ekraan ➔" to "NEXT"
        )
        for ((idx, pair) in tileItems.withIndex()) {
            val btn = makePill(pair.first, "#1E40AF", "#FFFFFF", 11f).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (idx < tileItems.lastIndex) marginEnd = dp(4)
                }
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    engine.tileWindow(pair.second)
                }
            }
            tileRow.addView(btn)
        }
        root.addView(tileRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(330)
            )
        }
        val contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(contentCol)
        root.addView(scroll)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Äpid ja aknad")
            .setView(root)
            .setNeutralButton("Värskenda", null)
            .setNegativeButton("Sulge", null)
            .create()

        fun loadList(refreshPinned: Boolean) {
            contentCol.removeAllViews()
            val loading = TextView(this).apply {
                text = "Laen YOGA aknaid ja äppe..."
                setTextColor(Color.LTGRAY)
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            contentCol.addView(loading)

            engine.fetchApps(refreshPinned) { res ->
                contentCol.removeAllViews()
                res.onFailure { err ->
                    val errTv = TextView(this).apply {
                        text = "Ei saanud nimekirja: ${err.message}"
                        setTextColor(Color.parseColor("#FCA5A5"))
                    }
                    contentCol.addView(errTv)
                }.onSuccess { data ->
                    val winHdr = TextView(this).apply {
                        text = "LAHTISED AKNAD (klikk: ette / minimeeri)"
                        setTextColor(Color.parseColor("#7DD3FC"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, dp(2), 0, dp(6))
                    }
                    contentCol.addView(winHdr)

                    for (w in data.windows) {
                        val badge = when {
                            w.active && !w.minimized -> "● "
                            w.minimized -> "▫ "
                            else -> ""
                        }
                        val bg = when {
                            w.active && !w.minimized -> "#113A2F"
                            w.minimized -> "#10202B"
                            else -> "#153243"
                        }
                        val fg = if (w.active && !w.minimized) "#6EE7B7" else if (w.minimized) "#94A3B8" else "#FFFFFF"
                        val shortProc = if (w.proc.isNotEmpty()) "${w.proc}: " else ""
                        val item = makePill("$badge$shortProc${w.title}", bg, fg, 12f).apply {
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(dp(10), dp(9), dp(10), dp(9))
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(5) }
                            setOnClickListener {
                                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                engine.triggerAppAction(hwnd = w.hwnd) {
                                    uiHandler.postDelayed({ if (dialog.isShowing) loadList(false) }, 250L)
                                }
                            }
                        }
                        contentCol.addView(item)
                    }

                    if (data.pinned.isNotEmpty()) {
                        val pinHdr = TextView(this).apply {
                            text = "TASKBARILE PINNITUD ÄPID"
                            setTextColor(Color.parseColor("#FCD34D"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                            typeface = Typeface.DEFAULT_BOLD
                            setPadding(0, dp(10), 0, dp(6))
                        }
                        contentCol.addView(pinHdr)

                        for (p in data.pinned) {
                            val item = makePill("▶ ${p.name}", "#18374A", "#FFFFFF", 12f).apply {
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                setPadding(dp(10), dp(9), dp(10), dp(9))
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(5) }
                                setOnClickListener {
                                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                                    engine.triggerAppAction(lnk = p.lnk, target = p.target) {
                                        uiHandler.postDelayed({ if (dialog.isShowing) loadList(false) }, 650L)
                                    }
                                }
                            }
                            contentCol.addView(item)
                        }
                    }
                }
            }
        }

        dialog.show()
        loadList(false)

        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
            loadList(true)
        }
    }

    // --- Ühenduse dialoog (Wi-Fi UDP & Bluetooth HID) ---

    private fun showConnectionDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(40)
            ).apply { bottomMargin = dp(10) }
        }

        val udpBtn = makePill("Wi-Fi UDP (Soovitatav)", if (!engine.useBluetooth) "#1D4ED8" else "#1E293B", "#FFFFFF", 12f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(6) }
        }
        val btBtn = makePill("Bluetooth HID", if (engine.useBluetooth) "#1D4ED8" else "#1E293B", "#FFFFFF", 12f).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        modeRow.addView(udpBtn)
        modeRow.addView(btBtn)
        box.addView(modeRow)

        val contentHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(contentHolder)

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Arvuti ühendus")
            .setView(box)
            .setNegativeButton("Sulge", null)
            .create()

        fun populateUdp() {
            contentHolder.removeAllViews()
            val ipEdit = EditText(this).apply {
                hint = "Arvuti IP (nt 192.168.1.50)"
                setText(engine.targetIp)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.GRAY)
            }
            contentHolder.addView(ipEdit)

            val saveIpBtn = Button(this).apply {
                text = "Ühenda selle IP-ga"
                setOnClickListener {
                    engine.setUdpTarget(ipEdit.text.toString(), "")
                    dialog.dismiss()
                }
            }
            contentHolder.addView(saveIpBtn)

            val scanBtn = Button(this).apply {
                text = "Otsi automaatselt Wi-Fi võrgust"
            }
            val foundList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            scanBtn.setOnClickListener {
                scanBtn.text = "Otsin..."
                foundList.removeAllViews()
                engine.discoverPcs { pcs ->
                    scanBtn.text = "Otsi uuesti"
                    if (pcs.isEmpty()) {
                        val tv = TextView(this).apply {
                            text = "Ühtegi MoKeReceiver.exe-d ei leitud. Kontrolli, et programm käib YOGA-s ja tulemüür lubab."
                            setTextColor(Color.parseColor("#FCA5A5"))
                            setPadding(0, dp(6), 0, dp(6))
                        }
                        foundList.addView(tv)
                    } else {
                        for ((ip, host) in pcs) {
                            val b = Button(this).apply {
                                text = "Vali: $host ($ip)"
                                setOnClickListener {
                                    engine.setUdpTarget(ip, host)
                                    dialog.dismiss()
                                }
                            }
                            foundList.addView(b)
                        }
                    }
                }
            }
            contentHolder.addView(scanBtn)
            contentHolder.addView(foundList)
        }

        @SuppressLint("MissingPermission")
        fun populateBt() {
            contentHolder.removeAllViews()
            if (!engine.hasBtPermission()) {
                val permBtn = Button(this).apply {
                    text = "Luba Bluetoothi kasutamine"
                    setOnClickListener {
                        ensureBtAndInit()
                        dialog.dismiss()
                    }
                }
                contentHolder.addView(permBtn)
                return
            }
            val info = TextView(this).apply {
                text = "Vali eelnevalt Windowsiga paaritatud arvuti:"
                setTextColor(Color.LTGRAY)
                setPadding(0, 0, 0, dp(6))
            }
            contentHolder.addView(info)
            for (dev in engine.getPairedDevices()) {
                val b = Button(this).apply {
                    text = engine.safeDeviceName(dev)
                    setOnClickListener {
                        engine.connectBtDevice(dev)
                        dialog.dismiss()
                    }
                }
                contentHolder.addView(b)
            }
        }

        udpBtn.setOnClickListener {
            engine.setTransportMode(false)
            udpBtn.setBackgroundDrawableSafe("#1D4ED8")
            btBtn.setBackgroundDrawableSafe("#1E293B")
            populateUdp()
        }
        btBtn.setOnClickListener {
            engine.setTransportMode(true)
            ensureBtAndInit()
            btBtn.setBackgroundDrawableSafe("#1D4ED8")
            udpBtn.setBackgroundDrawableSafe("#1E293B")
            populateBt()
        }

        if (engine.useBluetooth) populateBt() else populateUdp()
        dialog.show()
    }

    // --- Seadete ja config.txt redaktori dialoog ---

    private fun showConfigDialog() {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val sensLabel = TextView(this).apply {
            text = "Hiire tundlikkus: ${"%.1f".format(trackpad.sensitivity)}x"
            setTextColor(Color.WHITE)
        }
        val sensSeek = SeekBar(this).apply {
            max = 30
            progress = ((trackpad.sensitivity - 0.5f) * 10f).toInt().coerceIn(0, 30)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = 0.5f + p / 10f
                    trackpad.sensitivity = v
                    sensLabel.text = "Hiire tundlikkus: ${"%.1f".format(v)}x"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    MoKeConfig.saveSensitivity(this@MainActivity, trackpad.sensitivity)
                }
            })
        }
        box.addView(sensLabel)
        box.addView(sensSeek)

        val cfgTitle = TextView(this).apply {
            text = "\nNuppude seadistus (config.txt):"
            setTextColor(Color.WHITE)
        }
        box.addView(cfgTitle)

        val cfgEdit = EditText(this).apply {
            setText(MoKeConfig.loadConfigText(this@MainActivity))
            setTextColor(Color.parseColor("#E2E8F0"))
            setBackgroundColor(Color.parseColor("#0F172A"))
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            minLines = 10
        }
        box.addView(cfgEdit)

        val pullBtn = Button(this).apply {
            text = "Tõmba config.txt arvutist (Wi-Fi)"
            setOnClickListener {
                engine.fetchTextFromPc("config.txt") { res ->
                    res.onSuccess { txt ->
                        cfgEdit.setText(txt)
                        Toast.makeText(this@MainActivity, "Laetud! Vajuta Salvesta.", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(this@MainActivity, "Viga: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        box.addView(pullBtn)

        val resetBtn = Button(this).apply {
            text = "Taasta vaikeväärtused"
            setOnClickListener { cfgEdit.setText(MoKeConfig.DEFAULT_CONFIG) }
        }
        box.addView(resetBtn)

        scroll.addView(box)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("MoKe seaded")
            .setView(scroll)
            .setPositiveButton("Salvesta") { _, _ ->
                MoKeConfig.saveConfigText(this, cfgEdit.text.toString())
                reloadButtonsFromConfig()
            }
            .setNegativeButton("Loobu", null)
            .show()
    }

    private fun ensureBtAndInit() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !engine.hasBtPermission()) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ),
                101
            )
        } else {
            engine.initBtIfNeeded()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            engine.initBtIfNeeded()
        }
    }

    private fun makePill(label: String, bgHex: String, txtHex: String, sp: Float): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(txtHex))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundDrawableSafe(bgHex)
        }
    }

    private fun View.setBackgroundDrawableSafe(hex: String) {
        background = GradientDrawable().apply {
            setColor(Color.parseColor(hex))
            cornerRadius = 10f * density
        }
    }
}
