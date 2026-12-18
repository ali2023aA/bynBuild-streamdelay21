package app.streamdelay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private val tap = TapProcessor()
    private var player: ExoPlayer? = null
    private var current = ""
    private var allChannels: List<Channel> = emptyList()
    private val shown = ArrayList<Channel>()
    private var busy = false
    private var mic: MicRecorder? = null
    private val history = ArrayList<String>()

    private lateinit var urlEdit: EditText
    private lateinit var searchEdit: EditText
    private lateinit var listView: ListView
    private lateinit var listAdapter: ArrayAdapter<String>
    private lateinit var countText: TextView
    private lateinit var statusText: TextView
    private lateinit var lagSpinner: Spinner
    private lateinit var goBtn: Button
    private lateinit var meterStream: ProgressBar
    private lateinit var meterMic: ProgressBar
    private lateinit var progress: ProgressBar
    private lateinit var mStatus: TextView
    private lateinit var resultBig: TextView
    private lateinit var resultText: TextView
    private lateinit var historyText: TextView

    private val lagChoices = intArrayOf(15, 25, 30)
    private val settings by lazy { getSharedPreferences("stream_delay_settings", MODE_PRIVATE) }
    private val savedListPrefs by lazy { getSharedPreferences("stream_delay_audio_list", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildPlayer()
        buildUi()
        restoreSettings()
        restoreSavedAudioList()
        meterLoop()
    }

    // ---------- Player ----------

    private fun buildPlayer() {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("VLC/3.0.18 LibVLC/3.0.18")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
        val sourceFactory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
        val p = ExoPlayer.Builder(this, TapRenderersFactory(this, tap))
            .setMediaSourceFactory(sourceFactory)
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        p.volume = 0f
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                setStatus("تعذر تشغيل الرابط: " + (error.message ?: error.errorCodeName))
            }

            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> setStatus("جارٍ التحميل...")
                    Player.STATE_READY -> setStatus("القناة تعمل. صوت البث يُحلَّل بصمت.")
                    else -> {}
                }
            }
        })
        player = p
    }

    private fun play(url: String) {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) {
            setStatus("اكتب رابطاً صحيحاً يبدأ بـ http أو https.")
            return
        }
        playMedia(Uri.parse(u), "جارٍ الاتصال بالقناة...")
    }

    private fun playMedia(uri: Uri, message: String) {
        current = uri.toString()
        if (::listAdapter.isInitialized) listAdapter.notifyDataSetChanged()
        val p = player ?: return
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
        p.playWhenReady = true
        setStatus(message)
    }

    // ---------- UI ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- Theme (soft, eye-friendly palette) ----------
    private val cBg = Color.parseColor("#F1F4F2")
    private val cCard = Color.parseColor("#FFFFFF")
    private val cPrimary = Color.parseColor("#2F7D6D")
    private val cPrimaryDark = Color.parseColor("#235F53")
    private val cTonal = Color.parseColor("#E1EEEA")
    private val cField = Color.parseColor("#EEF3F1")
    private val cText = Color.parseColor("#1F2D2A")
    private val cMuted = Color.parseColor("#667772")

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(color)
        if (strokeColor != null) g.setStroke(dp(1), strokeColor)
        return g
    }

    private fun ripple(base: GradientDrawable, rippleColor: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), base, null)

    private fun label(text: String, size: Float = 15f, bold: Boolean = false, color: Int = cText): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(t.typeface, Typeface.BOLD)
        t.setPadding(0, dp(6), 0, dp(2))
        return t
    }

    private fun button(text: String, primary: Boolean = false, size: Float = 14f, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.textSize = size
        b.isAllCaps = false
        b.stateListAnimator = null
        b.elevation = 0f
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding(dp(10), dp(8), dp(10), dp(8))
        if (primary) {
            b.setTextColor(Color.WHITE)
            b.background = ripple(rounded(cPrimary, 14), Color.parseColor("#55FFFFFF"))
        } else {
            b.setTextColor(cPrimaryDark)
            b.background = ripple(rounded(cTonal, 14), Color.parseColor("#332F7D6D"))
        }
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        b.layoutParams = lp
        return b
    }

    private fun field(e: EditText) {
        e.background = rounded(cField, 12)
        e.setPadding(dp(14), dp(12), dp(14), dp(12))
        e.setTextColor(cText)
        e.setHintTextColor(cMuted)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        e.layoutParams = lp
    }

    private val cSel = Color.parseColor("#2F7D6D")

    /** A small titled window with rounded corners. */
    private fun panel(title: String): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(cCard, 16, Color.parseColor("#DCE6E2"))
        c.setPadding(dp(10), dp(8), dp(10), dp(10))
        val t = label(title, 14f, true, cPrimary)
        t.setPadding(0, 0, 0, dp(2))
        c.addView(t)
        return c
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0, side: Int = 0): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(w, h, weight)
        l.topMargin = dp(top)
        l.leftMargin = dp(side)
        l.rightMargin = dp(side)
        return l
    }

    private fun meterRow(text: String, bar: ProgressBar): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        val l = label(text, 12f, false, cMuted)
        l.minWidth = dp(64)
        r.addView(l)
        r.addView(bar, lp(0, dp(10), 1f))
        return r
    }

    private fun buildUi() {
        window.statusBarColor = cPrimary
        window.navigationBarColor = cBg
        val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(8), dp(8), dp(8), dp(12))

        // ----- Header: name + title -----
        val header = LinearLayout(this)
        header.orientation = LinearLayout.VERTICAL
        header.gravity = Gravity.CENTER_HORIZONTAL
        val hbg = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#2F7D6D"), Color.parseColor("#3E9483"))
        )
        hbg.cornerRadius = dp(18).toFloat()
        header.background = hbg
        header.setPadding(dp(14), dp(10), dp(14), dp(12))

        val author = TextView(this)
        author.text = "ALI HASSAN"
        author.textSize = 14f
        author.letterSpacing = 0.18f
        author.setTypeface(author.typeface, Typeface.BOLD)
        author.setTextColor(Color.WHITE)
        author.textDirection = View.TEXT_DIRECTION_LTR
        author.gravity = Gravity.CENTER
        author.background = rounded(Color.parseColor("#33FFFFFF"), 20)
        author.setPadding(dp(18), dp(4), dp(18), dp(4))
        header.addView(author, LinearLayout.LayoutParams(WRAP, WRAP))
        val title = label("مقياس تأخير البث", 22f, true, Color.WHITE)
        title.gravity = Gravity.CENTER
        title.setPadding(0, dp(6), 0, 0)
        header.addView(title, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP))

        // ----- Middle row: right column + left column (RTL: first child is on the right) -----
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.isBaselineAligned = false

        // Right column
        val right = LinearLayout(this)
        right.orientation = LinearLayout.VERTICAL

        val pFile = panel("اختيار ملف")
        pFile.addView(button("فتح ملف (M3U / CFG / TXT / XML)", size = 12f) { pickFile() })
        pFile.addView(button("حفظ القائمة داخل التطبيق", size = 12f) { saveAudioList() })
        pFile.addView(button("حذف القائمة المحفوظة", size = 12f) { confirmDeleteAudioList() })
        right.addView(pFile, lp(MATCH, WRAP))

        val pSet = panel("حفظ الإعدادات")
        lagSpinner = Spinner(this)
        lagSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                "15 ثانية",
                "25 ثانية",
                "30 ثانية"
            )
        )
        lagSpinner.setSelection(0)
        val spinnerBox = LinearLayout(this)
        spinnerBox.background = rounded(cField, 12)
        spinnerBox.setPadding(dp(4), dp(0), dp(4), dp(0))
        spinnerBox.addView(lagSpinner, LinearLayout.LayoutParams(MATCH, WRAP))
        pSet.addView(spinnerBox, lp(MATCH, WRAP, 0f, 4))
        pSet.addView(button("حفظ إعدادات التطبيق", size = 12f) { saveSettings(showMessage = true) })
        val listen = CheckBox(this)
        listen.text = "اسمع صوت البث (أوقفه قبل القياس)"
        listen.textSize = 12f
        listen.setTextColor(cText)
        listen.buttonTintList = ColorStateList.valueOf(cPrimary)
        listen.setOnCheckedChangeListener { _, checked -> player?.volume = if (checked) 1f else 0f }
        pSet.addView(listen, lp(MATCH, WRAP, 0f, 4))
        right.addView(pSet, lp(MATCH, WRAP, 0f, 8))
        row.addView(right, lp(0, WRAP, 4f, 0, 4))

        // Left column
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL

        val pUrl = panel("رابط")
        val urlRow = LinearLayout(this)
        urlRow.orientation = LinearLayout.HORIZONTAL
        urlRow.gravity = Gravity.CENTER_VERTICAL
        urlEdit = EditText(this)
        urlEdit.hint = "http"
        urlEdit.inputType = InputType.TYPE_TEXT_VARIATION_URI
        urlEdit.setSingleLine(true)
        urlEdit.textDirection = View.TEXT_DIRECTION_LTR
        urlEdit.gravity = Gravity.START
        urlEdit.textSize = 13f
        field(urlEdit)
        urlRow.addView(urlEdit, lp(0, WRAP, 1f))
        val playBtn = button("تشغيل", true, 12f) { play(urlEdit.text.toString()) }
        urlRow.addView(playBtn, lp(WRAP, WRAP, 0f, 0, 4))
        pUrl.addView(urlRow, lp(MATCH, WRAP))
        left.addView(pUrl, lp(MATCH, WRAP))

        val pList = panel("صوتيات")
        searchEdit = EditText(this)
        searchEdit.hint = "ابحث في القنوات"
        searchEdit.setSingleLine(true)
        searchEdit.textSize = 13f
        searchEdit.visibility = View.GONE
        field(searchEdit)
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refreshList() }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        pList.addView(searchEdit)

        countText = label("", 12f, false, cMuted)
        pList.addView(countText)

        // The row of the channel being played is filled with a strong colour.
        listAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList<String>()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                val sel = current.isNotEmpty() && position < shown.size && shown[position].url == current
                val name = getItem(position) ?: ""
                v.text = if (sel) "▶  $name" else name
                v.textSize = 13f
                v.minHeight = dp(38)
                v.minimumHeight = dp(38)
                v.gravity = Gravity.CENTER_VERTICAL
                v.setPadding(dp(12), dp(6), dp(12), dp(6))
                v.setBackgroundColor(if (sel) cSel else Color.TRANSPARENT)
                v.setTextColor(if (sel) Color.WHITE else cText)
                v.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
                return v
            }
        }
        listView = ListView(this)
        listView.adapter = listAdapter
        listView.visibility = View.GONE
        listView.background = rounded(cField, 12)
        listView.outlineProvider = ViewOutlineProvider.BACKGROUND
        listView.clipToOutline = true
        listView.setOnTouchListener { v, _ ->
            v.parent.requestDisallowInterceptTouchEvent(true)
            false
        }
        listView.setOnItemClickListener { _, _, pos, _ ->
            if (pos in 0 until shown.size) {
                urlEdit.setText(shown[pos].url)
                play(shown[pos].url)
            }
        }
        pList.addView(listView, lp(MATCH, dp(150), 0f, 4))

        statusText = label("", 12f)
        pList.addView(statusText)
        left.addView(pList, lp(MATCH, WRAP, 0f, 8))
        row.addView(left, lp(0, WRAP, 5f, 0, 4))
        root.addView(row, lp(MATCH, WRAP, 0f, 8))

        // ----- Bottom: measurement window -----
        val pMeasure = panel("القياس")
        pMeasure.addView(label("شغّل نفس القناة على التلفزيون، وضع الهاتف قرب سماعته وأبعده عن أي صوت آخر، ثم اضغط «ابدأ القياس».", 12f, false, cMuted))
        goBtn = button("ابدأ القياس", true) { startMeasure() }
        pMeasure.addView(goBtn)

        meterStream = bar(100)
        meterMic = bar(100)
        pMeasure.addView(meterRow("صوت البث", meterStream), lp(MATCH, WRAP, 0f, 6))
        pMeasure.addView(meterRow("الميكروفون", meterMic), lp(MATCH, WRAP, 0f, 2))
        progress = bar(1000)
        pMeasure.addView(progress, lp(MATCH, dp(10), 0f, 6))

        mStatus = label("", 14f)
        pMeasure.addView(mStatus)

        resultBig = label("", 40f, true, cPrimary)
        resultBig.gravity = Gravity.CENTER
        pMeasure.addView(resultBig)
        resultText = label("", 16f)
        resultText.gravity = Gravity.CENTER
        pMeasure.addView(resultText)
        historyText = label("", 13f, false, cMuted)
        pMeasure.addView(historyText)
        root.addView(pMeasure, lp(MATCH, WRAP, 1f, 8))

        val sv = ScrollView(this)
        sv.setBackgroundColor(cBg)
        sv.isFillViewport = true
        sv.addView(root, ViewGroup.LayoutParams(MATCH, WRAP))
        setContentView(sv)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    private fun bar(max: Int): ProgressBar {
        val b = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        b.max = max
        b.progressTintList = ColorStateList.valueOf(cPrimary)
        b.progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCE6E2"))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10))
        lp.topMargin = dp(4)
        b.layoutParams = lp
        return b
    }

    private fun setStatus(s: String) { ui.post { statusText.text = s } }
    private fun setMStatus(s: String) { ui.post { mStatus.text = s } }

    private fun meterLoop() {
        ui.post(object : Runnable {
            override fun run() {
                if (::meterStream.isInitialized) {
                    meterStream.progress = (tap.level * 400).coerceIn(0f, 100f).roundToInt()
                    meterMic.progress = ((mic?.level ?: 0f) * 400).coerceIn(0f, 100f).roundToInt()
                }
                ui.postDelayed(this, 100)
            }
        })
    }

    // ---------- Files ----------

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, 11)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode != 11) return
        val name = uri.lastPathSegment ?: "list"
        setStatus("جارٍ قراءة الملف...")
        Thread {
            try {
                val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val parsed = parseList(text, name)
                ui.post {
                    allChannels = parsed
                    if (parsed.isEmpty()) {
                        setStatus("لم أجد أي رابط صوتي داخل الملف.")
                    } else {
                        searchEdit.visibility = View.VISIBLE
                        listView.visibility = View.VISIBLE
                        setStatus("تم تحميل ${parsed.size} رابط صوتي.")
                    }
                    refreshList()
                }
            } catch (e: Exception) {
                setStatus("تعذر قراءة الملف.")
            }
        }.start()
    }

    private fun saveAudioList() {
        if (allChannels.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage("افتح ملف الصوتيات أولاً، ثم احفظ القائمة داخل التطبيق.")
                .setPositiveButton("حسناً", null)
                .show()
            return
        }
        val json = org.json.JSONArray()
        allChannels.forEach { channel ->
            json.put(org.json.JSONObject().put("name", channel.name).put("url", channel.url))
        }
        savedListPrefs.edit().putString("channels_json", json.toString()).apply()
        setStatus("تم حفظ قائمة الصوتيات داخل التطبيق (${allChannels.size} رابط). ستبقى بعد إغلاق التطبيق.")
    }

    private fun restoreSavedAudioList() {
        val raw = savedListPrefs.getString("channels_json", null) ?: return
        try {
            val json = org.json.JSONArray(raw)
            val restored = ArrayList<Channel>()
            for (i in 0 until json.length()) {
                val item = json.getJSONObject(i)
                val name = item.optString("name")
                val url = item.optString("url")
                if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                    restored.add(Channel(name.ifBlank { url }, url))
                }
            }
            if (restored.isNotEmpty()) {
                allChannels = restored
                searchEdit.visibility = View.VISIBLE
                listView.visibility = View.VISIBLE
                refreshList()
                setStatus("تم استرجاع قائمة الصوتيات المحفوظة (${restored.size} رابط).")
            }
        } catch (_: Exception) {
            savedListPrefs.edit().remove("channels_json").apply()
        }
    }

    private fun confirmDeleteAudioList() {
        AlertDialog.Builder(this)
            .setTitle("حذف قائمة الصوتيات")
            .setMessage("هل تريد حذف القائمة المحفوظة من التطبيق؟ لن يؤثر ذلك على الملف الأصلي في هاتفك.")
            .setPositiveButton("حذف") { _, _ ->
                savedListPrefs.edit().remove("channels_json").apply()
                allChannels = emptyList()
                shown.clear()
                if (::listAdapter.isInitialized) listAdapter.clear()
                if (::listView.isInitialized) listView.visibility = View.GONE
                if (::searchEdit.isInitialized) searchEdit.visibility = View.GONE
                if (::countText.isInitialized) countText.text = ""
                setStatus("تم حذف قائمة الصوتيات المحفوظة من التطبيق.")
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun restoreSettings() {
        urlEdit.setText(settings.getString("stream_url", "") ?: "")
        val savedLag = settings.getInt("record_seconds", lagChoices.first())
        val index = lagChoices.indexOf(savedLag).let { if (it >= 0) it else 0 }
        lagSpinner.setSelection(index)
    }

    private fun saveSettings(showMessage: Boolean) {
        val selectedSeconds = lagChoices.getOrElse(lagSpinner.selectedItemPosition) { lagChoices.first() }
        settings.edit()
            .putString("stream_url", urlEdit.text.toString())
            .putInt("record_seconds", selectedSeconds)
            .apply()
        if (showMessage) setStatus("تم حفظ الإعدادات. ستبقى عند إغلاق التطبيق وفتحه مجدداً.")
    }

    private fun refreshList() {
        val q = searchEdit.text.toString().trim().lowercase()
        val hits = allChannels.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.url.lowercase().contains(q) }
        shown.clear()
        shown.addAll(hits.take(300))
        listAdapter.clear()
        listAdapter.addAll(shown.map { it.name })
        listAdapter.notifyDataSetChanged()
        countText.text = if (allChannels.isEmpty()) "" else "${hits.size} رابط صوتي" + if (hits.size > shown.size) " (أول 300 معروضة، استخدم البحث)" else ""
    }

    // ---------- Measurement ----------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) startMeasure()
            else setMStatus("لا يمكن القياس بدون إذن الميكروفون. فعّله من إعدادات التطبيق.")
        }
    }

    private fun startMeasure() {
        if (busy) return
        val p = player
        if (current.isEmpty() || p == null || p.playbackState != Player.STATE_READY || !p.playWhenReady) {
            setMStatus("شغّل قناة أولاً من الخطوة 1 وانتظر حتى تعمل.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            return
        }
        val sr = tap.sampleRate
        if (sr <= 0) {
            setMStatus("لا يصل صوت من البث. جرّب قناة أخرى.")
            return
        }
        busy = true
        goBtn.isEnabled = false
        resultBig.text = ""
        resultText.text = ""

        val maxLag = lagChoices[lagSpinner.selectedItemPosition]
        val total = maxLag
        val sEnv = EnvBuilder(sr)
        val mEnv = EnvBuilder(MIC_RATE)
        val recorder = MicRecorder(mEnv)
        if (!recorder.start()) {
            setMStatus("تعذر تشغيل الميكروفون.")
            busy = false
            goBtn.isEnabled = true
            return
        }
        mic = recorder
        tap.envBuilder = sEnv
        val t0 = SystemClock.elapsedRealtime()
        ui.post(object : Runnable {
            override fun run() {
                val el = (SystemClock.elapsedRealtime() - t0) / 1000.0
                progress.progress = (el / total * 1000).coerceIn(0.0, 1000.0).roundToInt()
                if (el >= total) {
                    finishMeasure(sEnv, mEnv, recorder, maxLag)
                } else {
                    mStatus.text = "جارٍ التسجيل... متبقي ${(total - el).toInt() + 1} ثانية"
                    ui.postDelayed(this, 250)
                }
            }
        })
    }

    private fun finishMeasure(sEnv: EnvBuilder, mEnv: EnvBuilder, recorder: MicRecorder, maxLag: Int) {
        tap.envBuilder = null
        mStatus.text = "جارٍ الحساب..."
        Thread {
            recorder.stop()
            val sRms = sEnv.overallRms()
            val mRms = mEnv.overallRms()
            var a = sEnv.finishBands()
            var b = mEnv.finishBands()
            val shift = ((mEnv.startNs - sEnv.startNs) / 1e9 * ENV_HZ).roundToInt()
            if (shift > 0 && shift < a[0].size) a = Array(3) { a[it].copyOfRange(shift, a[it].size) }
            else if (shift < 0 && -shift < b[0].size) b = Array(3) { b[it].copyOfRange(-shift, b[it].size) }
            val res = if (sRms < 1e-4 || mRms < 1e-3) null else estimateDelay(a, b, maxLag.toDouble())
            ui.post {
                mic = null
                busy = false
                goBtn.isEnabled = true
                progress.progress = 0
                when {
                    sRms < 1e-4 -> mStatus.text = "لا يصل صوت من البث. جرّب قناة أخرى."
                    mRms < 1e-3 -> mStatus.text = "صوت الميكروفون ضعيف جداً. قرّب الهاتف من سماعة التلفزيون ثم أعد القياس."
                    res == null -> mStatus.text = "التسجيل قصير. أعد القياس."
                    else -> {
                        mStatus.text = ""
                        lastMicRms = mRms
                        showResult(res)
                    }
                }
            }
        }.start()
    }

    private var lastMicRms: Double = 0.0

    private fun showResult(r: DelayResult) {
        val absLag = abs(r.lag)
        val recordingLevel = when {
            lastMicRms >= 0.035 -> "تسجيل عالي"
            lastMicRms >= 0.012 -> "تسجيل متوسط"
            else -> "تسجيل منخفض"
        }
        // Accept a number only when the low/mid/high bands agree AND at least two separate
        // moments of the recording give the same delay (crowd/stadium sound, not commentary).
        val reliable = r.bandAgreement >= 0.66 && r.consistency >= 0.66
        if (!reliable) {
            val time0 = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            resultBig.text = "؟"
            resultText.text = "لم يتأكد القياس: لا يوجد صوت ملعب/جمهور مشترك واضح بين البث والتلفزيون.\n" +
                "أعد القياس بمدة 25 أو 30 ثانية وفيها هتاف أو صفارة أو هدف، وقرّب الهاتف من التلفزيون.\n$recordingLevel"
            history.add(0, "$time0  ·  غير مؤكد  ·  $recordingLevel")
            historyText.text = history.take(6).joinToString("\n")
            return
        }
        val num = String.format(Locale.US, "%.1f", absLag)
        resultBig.text = "$num ثانية"
        val sentence = when {
            absLag < 0.1 -> "البث الصوتي وصوت الستلايت متزامنان تقريباً."
            r.lag > 0 -> "البث الصوتي يسبق بث الستلايت بهذا الفارق."
            else -> "البث الصوتي متأخر عن بث الستلايت بهذا الفارق."
        }
        resultText.text = "$sentence\n$recordingLevel"
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        history.add(0, "$time  ·  ${if (r.lag >= 0) "+" else "−"}$num ث  ·  $recordingLevel")
        historyText.text = history.take(6).joinToString("\n")
    }

    override fun onPause() {
        saveSettings(showMessage = false)
        super.onPause()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        tap.envBuilder = null
        mic?.stop()
        player?.release()
        super.onDestroy()
    }
}
