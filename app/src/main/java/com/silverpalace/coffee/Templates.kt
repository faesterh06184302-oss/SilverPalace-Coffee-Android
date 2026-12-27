package com.silverpalace.coffee

import android.graphics.BitmapFactory
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

data class MatchResult(val score: Double, val x: Int, val y: Int, val w: Int, val h: Int)

/** Template PNGs + per-frame cached TM_CCOEFF_NORMED matching. */
class TemplateStore(val refW: Int, val refH: Int) {
    private val images = HashMap<String, Mat>()
    private val searchRois = HashMap<String, DoubleArray>()
    private val scaledCache = HashMap<String, Mat>()

    /** Templates shipped at capture-frame scale (1386x638): used as-is, never resized. */
    private val frameSized = setOf("peak", "peakstart", "done", "rating")

    fun loadTemplates(assets: android.content.res.AssetManager) {
        val names = assets.list("templates") ?: emptyArray()
        for (name in names) {
            if (!name.endsWith(".png")) continue
            val bmp = BitmapFactory.decodeStream(assets.open("templates/$name")) ?: continue
            val rgba = Mat()
            Utils.bitmapToMat(bmp, rgba)
            val bgr = Mat()
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            images[name.removeSuffix(".png")] = bgr
        }
    }

    fun loadRois(json: String) {
        val obj = JSONObject(json)
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val a = obj.getJSONArray(k)
            searchRois[k] = doubleArrayOf(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getDouble(3))
        }
    }

    fun has(key: String): Boolean = images.containsKey(key)

    fun scaled(key: String, fw: Int, fh: Int): Mat? {
        val src = images[key] ?: return null
        if (key in frameSized) return src
        val ck = key + ":" + fw + "x" + fh
        scaledCache[ck]?.let { return it }
        val tw = src.cols()
        val th = src.rows()
        val nw = maxOf(4, Math.round(tw.toFloat() * fw / refW))
        val nh = maxOf(4, Math.round(th.toFloat() * fh / refH))
        val dst = Mat()
        val interp = if (nw < tw) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR
        Imgproc.resize(src, dst, Size(nw.toDouble(), nh.toDouble()), 0.0, 0.0, interp)
        scaledCache[ck] = dst
        return dst
    }

    /** Match template `key` against frame (optionally restricted by normalized roi [x1,y1,x2,y2]). */
    fun match(frame: Mat, key: String, roiPx: IntArray? = null): MatchResult? {
        val tmpl = scaled(key, frame.cols(), frame.rows()) ?: return null
        val tw = tmpl.cols()
        val th = tmpl.rows()
        val fw = frame.cols()
        val fh = frame.rows()

        var r = roiPx
        if (r == null) {
            val sr = searchRois[key]
            if (sr != null) r = Profile.normRect(sr, fw, fh)
        }
        var x1 = 0
        var y1 = 0
        val search: Mat
        if (r != null) {
            x1 = r[0].coerceIn(0, fw - 1)
            y1 = r[1].coerceIn(0, fh - 1)
            val cw = (r[2] - x1).coerceAtMost(fw - x1)
            val ch = (r[3] - y1).coerceAtMost(fh - y1)
            if (cw < tw || ch < th) return null
            search = frame.submat(Rect(x1, y1, cw, ch))
        } else {
            if (fw < tw || fh < th) return null
            search = frame
        }
        val res = Mat()
        Imgproc.matchTemplate(search, tmpl, res, Imgproc.TM_CCOEFF_NORMED)
        val mm = Core.minMaxLoc(res)
        res.release()
        return MatchResult(mm.maxVal, x1 + mm.maxLoc.x.toInt(), y1 + mm.maxLoc.y.toInt(), tw, th)
    }
}

class FrameMatcher(val store: TemplateStore, val frame: Mat) {
    private val cache = HashMap<String, MatchResult?>()

    private fun ck(key: String, roi: IntArray?): String =
        if (roi == null) key else key + "@" + roi.joinToString(",")

    fun locate(key: String, roi: IntArray? = null): MatchResult? {
        val k = ck(key, roi)
        if (!cache.containsKey(k)) cache[k] = store.match(frame, key, roi)
        return cache[k]
    }

    fun score(key: String, roi: IntArray? = null): Double = locate(key, roi)?.score ?: 0.0
}
