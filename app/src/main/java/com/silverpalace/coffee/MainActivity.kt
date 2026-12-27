package com.silverpalace.coffee

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.opencv.android.OpenCVLoader
import java.util.concurrent.Executors

class MainActivity : Activity() {
    @Volatile private var stop = false
    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var logView: TextView
    private lateinit var statusView: TextView
    private val ui = Handler(Looper.getMainLooper())
    private var profile: Profile? = null
    private var store: TemplateStore? = null
    private val logBuf = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 40, 28, 20)
        }
        val title = TextView(this).apply { text = "白银咖啡助手"; textSize = 22f }
        root.addView(title)

        statusView = TextView(this).apply { text = "就绪"; textSize = 14f; setPadding(0, 12, 0, 12) }
        root.addView(statusView)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bQuick = Button(this).apply { text = "一键速刷" }
        val bPeak = Button(this).apply { text = "峰值营业" }
        val bStop = Button(this).apply { text = "停止" }
        row.addView(bQuick)
        row.addView(bPeak)
        row.addView(bStop)
        root.addView(row)

        val sv = ScrollView(this)
        logView = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.DKGRAY)
        }
        sv.addView(logView)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (!OpenCVLoader.initLocal()) {
            appendLog("OpenCV init failed")
        } else {
            appendLog("OpenCV ${OpenCVLoader.OPENCV_VERSION}")
        }
        try {
            loadAssets()
            val hasDaily = store?.has("daily") ?: false
            appendLog("assets loaded: profile=${profile?.refW}x${profile?.refH} templates=$hasDaily")
        } catch (e: Exception) {
            appendLog("assets error: $e")
        }

        bQuick.setOnClickListener { startRun("quick") }
        bPeak.setOnClickListener { startRun("peak") }
        bStop.setOnClickListener {
            stop = true
            statusView.text = "停止中…"
        }
    }

    private fun readAsset(name: String): String =
        assets.open(name).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun loadAssets() {
        val p = Profile(JSONObject(readAsset("profile.json")))
        val st = TemplateStore(p.refW, p.refH)
        st.loadTemplates(assets)
        st.loadRois(readAsset("rois.json"))
        profile = p
        store = st
    }

    private fun appendLog(msg: String) {
        ui.post {
            logBuf.append(msg).append('\n')
            if (logBuf.length > 40000) logBuf.delete(0, logBuf.length - 40000)
            logView.text = logBuf.toString()
        }
    }

    private fun setStatus(s: String) {
        ui.post { statusView.text = s }
    }

    private fun startRun(mode: String) {
        val p = profile
        val st = store
        if (p == null || st == null) {
            appendLog("assets not loaded")
            return
        }
        if (exec.isShutdown) return
        stop = false
        setStatus(if (mode == "peak") "峰值营业运行中…" else "速刷运行中…")
        exec.execute {
            try {
                val backend = RootBackend { msg -> appendLog(msg) }
                val det = ScreenDetector(p, st)
                val logger = { msg: String -> appendLog(msg) }

                val nav = CoffeeNavigator(backend, p, st, logger) { stop }
                val navRes = nav.run()
                appendLog("auto-nav: arrived=${navRes.arrived} steps=${navRes.steps} ${navRes.reason} path=${navRes.history.joinToString("->")}")
                if (!navRes.arrived) {
                    setStatus("导航失败")
                    return@execute
                }

                val engineMode = if (mode == "peak") CoffeeMode.PEAK else CoffeeMode.QUICK
                val cfg = EngineConfig(
                    mode = engineMode,
                    maxRounds = 1,
                    quickAutoLevel = p.engine?.optBoolean("quick_auto_level", false) ?: false,
                )
                val eng = CoffeeEngine(backend, det, p, cfg, { stop }, logger)
                val sum = eng.run()
                appendLog("done: ${sum.stopReason} rounds=${sum.roundsStarted} claims=${sum.claims} cups=${sum.cupsCompleted} ${sum.message}")
                setStatus("完成: ${sum.stopReason}")
            } catch (e: Throwable) {
                appendLog("ERROR: $e")
                setStatus("出错")
            }
        }
    }

    override fun onDestroy() {
        stop = true
        exec.shutdownNow()
        super.onDestroy()
    }
}
