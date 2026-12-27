package com.silverpalace.coffee

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

interface Backend {
    /** BGR frame scaled to 1386x638. */
    fun capture(): Mat
    fun tap(x: Int, y: Int)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long)
    fun hold(x: Int, y: Int, durationMs: Long)
    fun touchDown(x: Int, y: Int)
    fun touchUp()
    val screenW: Int
    val screenH: Int
}

/** Root (su) backend: screencap for frames, `input` for touches. */
class RootBackend(val log: (String) -> Unit) : Backend {
    override val screenW: Int = 2340
    override val screenH: Int = 1080
    private val frameW = 1386
    private val frameH = 638

    private fun run(cmd: String, timeoutS: Long = 15): ByteArray {
        val pb = ProcessBuilder("su", "-c", cmd)
        pb.redirectErrorStream(false)
        val p = pb.start()
        val out = ByteArrayOutputStream()
        val t = Thread { p.inputStream.copyTo(out) }
        t.start()
        val err = p.errorStream.readBytes()
        p.waitFor(timeoutS, TimeUnit.SECONDS)
        t.join(3000)
        if (err.isNotEmpty()) {
            val msg = String(err).trim()
            if (msg.isNotEmpty()) log("$cmd ! ${msg.take(200)}")
        }
        return out.toByteArray()
    }

    override fun capture(): Mat {
        val png = run("screencap -p")
        val bmp: Bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
            ?: throw RuntimeException("screencap decode failed (${png.size} bytes)")
        val scaled = Bitmap.createScaledBitmap(bmp, frameW, frameH, true)
        val rgba = Mat()
        Utils.bitmapToMat(scaled, rgba)
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()
        return bgr
    }

    override fun tap(x: Int, y: Int) {
        run("input tap $x $y")
    }

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        val d = durationMs.coerceAtLeast(40)
        run("input swipe $x1 $y1 $x2 $y2 $d")
    }

    override fun hold(x: Int, y: Int, durationMs: Long) {
        val d = durationMs.coerceAtLeast(20)
        run("input swipe $x $y $x $y $d")
    }

    override fun touchDown(x: Int, y: Int) {
        run("input motionevent DOWN $x $y")
    }

    override fun touchUp() {
        run("input touchscreen keyevent 0 2>/dev/null || true")
    }
}
