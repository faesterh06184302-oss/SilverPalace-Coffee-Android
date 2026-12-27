package com.silverpalace.coffee

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Loaded profile.json (honor_nthan00 merged with oneplus_ace2) with coordinate helpers. */
class Profile(val root: JSONObject) {
    val refW: Int
    val refH: Int
    val tiles: JSONObject
    val orderBar: JSONObject
    val dailyList: JSONObject
    val rois: JSONObject
    val buttons: JSONObject
    val thresholds: JSONObject
    val timings: JSONObject
    val navigation: JSONObject
    val engine: JSONObject?

    init {
        val ref = root.getJSONArray("reference_size")
        refW = ref.getInt(0)
        refH = ref.getInt(1)
        tiles = root.getJSONObject("tiles")
        orderBar = root.getJSONObject("order_bar")
        dailyList = root.getJSONObject("daily_list")
        rois = root.getJSONObject("rois")
        buttons = root.getJSONObject("buttons")
        thresholds = root.getJSONObject("thresholds")
        timings = root.getJSONObject("timings")
        navigation = root.getJSONObject("navigation")
        engine = root.optJSONObject("engine")
    }

    fun thr(k: String, def: Double): Double = if (thresholds.has(k)) thresholds.getDouble(k) else def
    fun timing(k: String, def: Double = 0.0): Double = if (timings.has(k)) timings.getDouble(k) else def

    fun buttonNorm(name: String): DoubleArray {
        val a = buttons.getJSONArray(name)
        return doubleArrayOf(a.getDouble(0), a.getDouble(1))
    }

    fun navButtonNorm(name: String): DoubleArray {
        val a = navigation.getJSONObject("buttons").getJSONArray(name)
        return doubleArrayOf(a.getDouble(0), a.getDouble(1))
    }

    fun roiNorm(name: String): DoubleArray {
        val a = rois.getJSONArray(name)
        return doubleArrayOf(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getDouble(3))
    }

    fun navRoiNorm(name: String): DoubleArray? {
        val r = navigation.optJSONObject("rois") ?: return null
        if (!r.has(name)) return null
        val a = r.getJSONArray(name)
        return doubleArrayOf(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getDouble(3))
    }

    // ---- normalized shapes ----
    fun tileCenterNorm(i: Int): DoubleArray {
        val col = i % 3
        val row = i / 3
        return doubleArrayOf(
            tiles.getDouble("origin_x") + tiles.getDouble("step_x") * col,
            tiles.getDouble("origin_y") + tiles.getDouble("step_y") * row,
        )
    }

    fun tileCropNorm(i: Int): DoubleArray {
        val c = tileCenterNorm(i)
        val hw = tiles.getDouble("crop_half_w")
        val hh = tiles.getDouble("crop_half_h")
        return doubleArrayOf(c[0] - hw, c[1] - hh, c[0] + hw, c[1] + hh)
    }

    fun tileSelectNorm(i: Int): DoubleArray {
        val c = tileCenterNorm(i)
        val cx = c[0] + tiles.getDouble("select_offset_x")
        val cy = c[1] + tiles.getDouble("select_offset_y")
        val hw = tiles.getDouble("select_half_w")
        val hh = tiles.getDouble("select_half_h")
        return doubleArrayOf(cx - hw, cy - hh, cx + hw, cy + hh)
    }

    fun orderBarNorm(): DoubleArray {
        val a = orderBar.getJSONArray("roi")
        return doubleArrayOf(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getDouble(3))
    }

    fun dailyLevelClickNorm(i: Int): DoubleArray =
        doubleArrayOf(
            dailyList.getDouble("click_x"),
            dailyList.getDouble("click_first_y") + dailyList.getDouble("step_y") * i,
        )

    companion object {
        fun normPoint(nx: Double, ny: Double, w: Int, h: Int): IntArray {
            val x = (nx * w).roundToInt().coerceIn(0, w - 1)
            val y = (ny * h).roundToInt().coerceIn(0, h - 1)
            return intArrayOf(x, y)
        }

        /** Same clamping as Python PixelRect: returns [x1, y1, x2, y2]. */
        fun normRect(rect: DoubleArray, w: Int, h: Int): IntArray {
            val x1 = (rect[0] * w).roundToInt().coerceIn(0, w - 1)
            val y1 = (rect[1] * h).roundToInt().coerceIn(0, h - 1)
            val x2 = maxOf(x1 + 1, minOf(w, (rect[2] * w).roundToInt()))
            val y2 = maxOf(y1 + 1, minOf(h, (rect[3] * h).roundToInt()))
            return intArrayOf(x1, y1, x2, y2)
        }
    }
}

fun JSONArray.toDoubleArray(): DoubleArray = DoubleArray(length()) { getDouble(it) }
