package com.silverpalace.coffee

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class FoamReading(val arrowY: Double, val zoneTopY: Int, val zoneBottomY: Int) {
    val zoneCenterY: Double get() = 0.5 * (zoneTopY + zoneBottomY)
}

class Pix(val w: Int, val h: Int, val ch: Int, val data: ByteArray) {
    fun v(x: Int, y: Int, c: Int): Int = data[(y * w + x) * ch + c].toInt() and 255
}

fun Mat.toPix(): Pix {
    val ch = channels()
    val buf = ByteArray(rows() * cols() * ch)
    get(0, 0, buf)
    return Pix(cols(), rows(), ch, buf)
}

private fun crop(frame: Mat, r: IntArray): Mat {
    val x1 = r[0].coerceIn(0, max(0, frame.cols() - 1))
    val y1 = r[1].coerceIn(0, max(0, frame.rows() - 1))
    val x2 = r[2].coerceIn(x1 + 1, frame.cols())
    val y2 = r[3].coerceIn(y1 + 1, frame.rows())
    return frame.submat(Rect(x1, y1, x2 - x1, y2 - y1))
}

private fun meanOf(m: Mat): Double {
    val p = m.toPix()
    if (p.data.isEmpty()) return 0.0
    var s = 0.0
    for (b in p.data) s += (b.toInt() and 255)
    return s / p.data.size
}

private fun stdOf(m: Mat): Double {
    val p = m.toPix()
    if (p.data.isEmpty()) return 0.0
    var s = 0.0
    var s2 = 0.0
    for (b in p.data) {
        val v = (b.toInt() and 255).toDouble()
        s += v
        s2 += v * v
    }
    val mean = s / p.data.size
    return sqrt(max(0.0, s2 / p.data.size - mean * mean))
}

class ScreenDetector(val profile: Profile, val store: TemplateStore) {

    fun matcher(frame: Mat): FrameMatcher = FrameMatcher(store, frame)

    // ------------------------------------------------------------ orders & tiles
    fun tileOrderScores(frame: Mat, step: Int): Array<DoubleArray> {
        val fw = frame.cols()
        val fh = frame.rows()
        val orderRect = Profile.normRect(profile.orderBarNorm(), fw, fh)
        val orderStrip = crop(frame, orderRect)

        val scale = min(fw / 1920.0, fh / 1080.0)
        val iconW = max(16, (77 * scale).roundToInt())
        val iconH = max(16, (80 * scale).roundToInt())
        val trimX = max(1, (5 * scale).roundToInt())
        val trimY = max(1, (5 * scale).roundToInt())

        val slotCount = profile.orderBar.getInt("slot_count")
        val stridePx = profile.orderBar.getDouble("slot_stride_x") * fw
        val padPx = profile.orderBar.getDouble("slot_search_pad_x") * fw
        val searchWPx = profile.orderBar.getDouble("slot_search_width_x") * fw
        val tileCount = 6 + step

        val out = Array(slotCount) { DoubleArray(tileCount) }
        for (j in 0 until tileCount) {
            val tRect = Profile.normRect(profile.tileCropNorm(j), fw, fh)
            val tileImg = crop(frame, tRect)
            if (tileImg.empty() || stdOf(tileImg) < 10.0) continue
            val resized = Mat()
            Imgproc.resize(tileImg, resized, Size(iconW.toDouble(), iconH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            val tw = iconW - 2 * trimX
            val th = iconH - 2 * trimY
            if (tw < 4 || th < 4 || orderStrip.cols() < tw || orderStrip.rows() < th) continue
            val tmpl = resized.submat(Rect(trimX, trimY, tw, th))
            val corr = Mat()
            Imgproc.matchTemplate(orderStrip, tmpl, corr, Imgproc.TM_CCOEFF_NORMED)
            val cw = corr.cols()
            val buf = FloatArray(corr.rows() * corr.cols())
            corr.get(0, 0, buf)
            for (i in 0 until slotCount) {
                val sX1 = max(0, min(cw - 1, (i * stridePx + padPx).roundToInt()))
                val sX2 = max(sX1 + 1, min(cw, (i * stridePx + padPx + searchWPx).roundToInt()))
                var best = -1.0
                for (r in 0 until corr.rows()) {
                    for (c in sX1 until sX2) {
                        val v = buf[r * cw + c].toDouble()
                        if (v > best) best = v
                    }
                }
                out[i][j] = Math.round(best * 1000.0) / 1000.0
            }
        }
        return out
    }

    fun detectOrder(frame: Mat, step: Int): List<Int>? {
        val s = tileOrderScores(frame, step)
        val beanThr = profile.thr("bean_match", 0.65)
        val itemThr = profile.thr("item_match", 0.66)
        val margin = profile.thr("item_margin", 0.0)

        if (step == 0) {
            val beanRow = doubleArrayOf(s[0][0], s[0][1], s[0][2])
            val bestBean = beanRow.indices.maxByOrNull { beanRow[it] } ?: return null
            if (beanRow[bestBean] < beanThr) return null
            if (margin > 0.0) {
                val sorted = beanRow.sortedDescending()
                if (sorted[0] - sorted[1] < margin) return null
            }
            val items = mutableListOf(bestBean)
            var best = 0.0
            var bj = -1
            for (r in 1 until s.size) {
                for (c in 3 until s[r].size) {
                    if (s[r][c] > best) {
                        best = s[r][c]
                        bj = c
                    }
                }
            }
            if (bj >= 0 && best > itemThr) items.add(bj)
            return items
        }

        val items = mutableListOf<Int>()
        for (r in 1 until s.size) {
            var best = 0.0
            var bj = -1
            for (c in 0 until s[r].size) {
                if (s[r][c] > best) {
                    best = s[r][c]
                    bj = c
                }
            }
            if (bj >= 0 && best > itemThr && !items.contains(bj)) items.add(bj)
        }
        return items
    }

    fun detectSelectedTiles(frame: Mat, step: Int): List<Int>? {
        val fw = frame.cols()
        val fh = frame.rows()
        val minCh = profile.thr("select_min_channel", 120.0).toInt()
        val emptyRatio = profile.thr("select_empty_ratio", 0.07)
        val confirmedRatio = profile.thr("select_confirmed_ratio", 0.16)
        val out = mutableListOf<Int>()
        for (j in 0 until 6 + step) {
            val r = Profile.normRect(profile.tileSelectNorm(j), fw, fh)
            val p = crop(frame, r).toPix()
            val n = p.w * p.h
            if (n == 0) continue
            var bright = 0
            for (i in 0 until n) {
                val o = i * p.ch
                val b = p.data[o].toInt() and 255
                val g = p.data[o + 1].toInt() and 255
                val rr = p.data[o + 2].toInt() and 255
                if (b > minCh && g > minCh && rr > minCh) bright++
            }
            val ratio = bright.toDouble() / n
            if (ratio >= confirmedRatio) out.add(j)
            else if (ratio > emptyRatio) return null
        }
        return out
    }

    fun isNextReady(frame: Mat, m: FrameMatcher? = null): Boolean {
        val fm = m ?: matcher(frame)
        if (store.has("next") && fm.score("next") <= 0.68) return false
        val fw = frame.cols()
        val fh = frame.rows()
        val roi = Profile.normRect(profile.roiNorm("next_ready"), fw, fh)
        val p = crop(frame, roi).toPix()
        if (p.w * p.h == 0) return false
        var maxG = 0
        for (i in 0 until p.w * p.h) {
            val g = p.data[i * p.ch + 1].toInt() and 255
            if (g > maxG) maxG = g
        }
        return maxG > profile.thr("next_ready_green_max", 180.0)
    }

    // ------------------------------------------------------------ daily list
    fun detectDailyLevels(frame: Mat): List<Int> {
        val fw = frame.cols()
        val fh = frame.rows()
        val dl = profile.dailyList
        val out = ArrayList<Int>()
        val tx1n = dl.getJSONArray("title_roi_x")
        val tdy = dl.getJSONArray("title_dy")
        val starXs = dl.getJSONArray("star_xs")
        val tx1 = (tx1n.getDouble(0) * fw).roundToInt()
        val tx2 = (tx1n.getDouble(1) * fw).roundToInt()
        val starHw = max(2, (dl.getDouble("star_half_w") * fw).roundToInt())
        val starHh = max(2, (dl.getDouble("star_half_h") * fh).roundToInt())
        val maxLevels = dl.getInt("max_levels")

        for (i in 0 until maxLevels) {
            val cy = ((dl.getDouble("first_y") + dl.getDouble("step_y") * i) * fh).roundToInt()
            val ty1 = max(0, cy + (tdy.getDouble(0) * fh).roundToInt())
            val ty2 = min(fh, cy + (tdy.getDouble(1) * fh).roundToInt())
            if (ty2 <= ty1 || tx2 <= tx1) break
            val titlePatch = frame.submat(Rect(tx1, ty1, tx2 - tx1, ty2 - ty1))
            if (titlePatch.empty() || meanOf(titlePatch) < 155.0) break
            var stars = 0
            for (si in 0 until starXs.length()) {
                val sx = (starXs.getDouble(si) * fw).roundToInt()
                val x1 = max(0, sx - starHw)
                val x2 = min(fw, sx + starHw)
                val y1 = max(0, cy - starHh)
                val y2 = min(fh, cy + starHh)
                if (x2 <= x1 || y2 <= y1) continue
                val p = frame.submat(Rect(x1, y1, x2 - x1, y2 - y1)).toPix()
                val n = p.w * p.h
                var dark = 0
                for (k in 0 until n) {
                    val g = p.data[k * p.ch + 1].toInt() and 255
                    if (g < 100) dark++
                }
                if (dark.toDouble() / n > 0.14) stars++
            }
            out.add(stars)
        }
        return out
    }

    fun isDailyLevelActive(frame: Mat, levelIndex: Int): Boolean {
        val fw = frame.cols()
        val fh = frame.rows()
        val dl = profile.dailyList
        val cy = ((dl.getDouble("click_first_y") + dl.getDouble("step_y") * levelIndex) * fh).roundToInt()
        val hh = max(2, (dl.getDouble("active_bar_half_h") * fh).roundToInt())
        val abx = dl.getJSONArray("active_bar_x")
        val x1 = (abx.getDouble(0) * fw).roundToInt()
        val x2 = max(x1 + 1, (abx.getDouble(1) * fw).roundToInt())
        val y1 = max(0, cy - hh)
        val y2 = min(fh, cy + hh)
        if (x2 > fw || y2 <= y1) return false
        val p = frame.submat(Rect(x1, y1, x2 - x1, y2 - y1)).toPix()
        var maxG = 0
        for (i in 0 until p.w * p.h) {
            val g = p.data[i * p.ch + 1].toInt() and 255
            if (g > maxG) maxG = g
        }
        return maxG >= 230
    }

    fun isCostRed(frame: Mat): Boolean {
        val fw = frame.cols()
        val fh = frame.rows()
        val roi = Profile.normRect(profile.roiNorm("cost_red"), fw, fh)
        val p = crop(frame, roi).toPix()
        val n = p.w * p.h
        if (n == 0) return false
        var red = 0
        for (i in 0 until n) {
            val o = i * p.ch
            val g = p.data[o + 1].toInt() and 255
            val r = p.data[o + 2].toInt() and 255
            if (r > 150 && g < 100) red++
        }
        return red.toDouble() / n > profile.thr("cost_red_min_ratio", 0.037)
    }

    // ------------------------------------------------------------ heat minigame
    fun detectHeatTargetY(frame: Mat, m: FrameMatcher? = null): Int? {
        val fw = frame.cols()
        val fh = frame.rows()
        val roi = Profile.normRect(profile.roiNorm("heat_mark"), fw, fh)
        val fm = m ?: matcher(frame)
        if (store.has("mark")) {
            val res = fm.locate("mark", roi)
            if (res != null && res.score >= 0.62) return res.y + res.h / 2
        }
        val p = crop(frame, roi).toPix()
        if (p.w * p.h == 0) return null
        val hits = ArrayList<Int>()
        for (y in 0 until p.h) {
            var c = 0
            for (x in 0 until p.w) {
                val b = p.v(x, y, 0)
                val g = p.v(x, y, 1)
                val r = p.v(x, y, 2)
                if (r > 190 && g > 150 && b < 140) c++
            }
            if (c.toDouble() / p.w > 0.15) hits.add(y)
        }
        if (hits.isEmpty()) return null
        return roi[1] + hits[hits.size / 2]
    }

    fun detectHeatFillTopY(frame: Mat): Int? {
        val fw = frame.cols()
        val fh = frame.rows()
        val roi = Profile.normRect(profile.roiNorm("heat_bar"), fw, fh)
        val p = crop(frame, roi).toPix()
        if (p.w * p.h == 0) return null
        val redThr = profile.thr("heat_fill_red", 140.0)
        val covThr = profile.thr("heat_fill_coverage", 0.55)
        val lit = BooleanArray(p.h)
        for (y in 0 until p.h) {
            var c = 0
            for (x in 0 until p.w) if (p.v(x, y, 2) > redThr) c++
            lit[y] = c.toDouble() / p.w > covThr
        }
        val kernel = max(3, (8.0 * fh / 1080.0).roundToInt())
        if (lit.size < kernel) {
            for (y in lit.indices) if (lit[y]) return roi[1] + y
            return null
        }
        for (y in 0..(lit.size - kernel)) {
            var cnt = 0
            for (k in 0 until kernel) if (lit[y + k]) cnt++
            if (cnt >= kernel - 1) return roi[1] + y
        }
        return null
    }

    fun isHeatReached(frame: Mat, goalY: Int): Boolean {
        val fw = frame.cols()
        val fh = frame.rows()
        val barRoi = Profile.normRect(profile.roiNorm("heat_bar"), fw, fh)
        val leadPx = max(1, (profile.thr("heat_lead_norm_y", 0.025) * fh).roundToInt())
        val bandH = max(3, (9.0 * fh / 1080.0).roundToInt())
        val y1 = max(0, min(fh - 1, goalY + leadPx))
        val y2 = max(y1 + 1, min(fh, y1 + bandH))
        if (y2 <= y1 || barRoi[2] <= barRoi[0]) return false
        val p = frame.submat(Rect(barRoi[0], y1, barRoi[2] - barRoi[0], y2 - y1)).toPix()
        val n = p.w * p.h
        if (n == 0) return false
        var c = 0
        for (i in 0 until n) if (p.data[i * p.ch + 2].toInt() and 255 > profile.thr("heat_fill_red", 140.0)) c++
        return c.toDouble() / n > profile.thr("heat_fill_coverage", 0.55)
    }

    // ------------------------------------------------------------ foam minigame
    fun detectFoamState(frame: Mat, m: FrameMatcher? = null): FoamReading? {
        val fw = frame.cols()
        val fh = frame.rows()
        val barRoi = Profile.normRect(profile.roiNorm("foam_bar"), fw, fh)
        val bar = crop(frame, barRoi).toPix()
        if (bar.w * bar.h == 0) return null
        val bright = ArrayList<Int>()
        for (y in 0 until bar.h) {
            var sb = 0.0; var sg = 0.0; var sr = 0.0
            for (x in 0 until bar.w) {
                sb += bar.v(x, y, 0); sg += bar.v(x, y, 1); sr += bar.v(x, y, 2)
            }
            val b = sb / bar.w; val g = sg / bar.w; val r = sr / bar.w
            if (r > 206 && g > 155 && b < 195 && r > b + 30) bright.add(y)
        }
        if (bright.isEmpty()) return null
        var runLen = 1
        var bestStartIdx = 0
        var bestLen = 0
        for (k in 1 until bright.size) {
            if (bright[k] - bright[k - 1] <= 3) {
                runLen++
            } else {
                if (runLen > bestLen) { bestLen = runLen; bestStartIdx = k - runLen }
                runLen = 1
            }
        }
        if (runLen > bestLen) { bestLen = runLen; bestStartIdx = bright.size - runLen }
        val minRun = max(8, (20.0 * fh / 1080.0).roundToInt())
        val maxRun = max(minRun + 10, (100.0 * fh / 1080.0).roundToInt())
        if (bestLen < minRun || bestLen > maxRun) return null
        val zoneTop = barRoi[1] + bright[bestStartIdx]
        val zoneBottom = barRoi[1] + bright[bestStartIdx + bestLen - 1]

        val arrowRoi = Profile.normRect(profile.roiNorm("foam_arrow"), fw, fh)
        var arrowY: Double? = null
        val fm = m ?: matcher(frame)
        if (store.has("arrow")) {
            val res = fm.locate("arrow", arrowRoi)
            if (res != null && res.score >= 0.51) arrowY = res.y + res.h / 2.0
        }
        if (arrowY == null) {
            val ap = crop(frame, arrowRoi).toPix()
            if (ap.w * ap.h > 0) {
                val hits = ArrayList<Int>()
                for (y in 0 until ap.h) {
                    var c = 0
                    for (x in 0 until ap.w) {
                        val mx = max(ap.v(x, y, 0), max(ap.v(x, y, 1), ap.v(x, y, 2)))
                        if (mx > 215) c++
                    }
                    if (c.toDouble() / ap.w > 0.12) hits.add(y)
                }
                if (hits.isNotEmpty()) arrowY = arrowRoi[1] + hits[hits.size / 2].toDouble()
            }
        }
        if (arrowY == null) return null
        return FoamReading(arrowY, zoneTop, zoneBottom)
    }
}
