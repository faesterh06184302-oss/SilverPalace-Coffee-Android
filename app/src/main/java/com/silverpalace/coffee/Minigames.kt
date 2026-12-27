package com.silverpalace.coffee

import org.opencv.core.Mat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class HeatController(
    val backend: Backend,
    val detector: ScreenDetector,
    val profile: Profile,
    val log: (String) -> Unit,
) {
    fun run(initialFrame: Mat) {
        val goalY = detector.detectHeatTargetY(initialFrame) ?: return
        val btn = profile.buttonNorm("minigame_hold")
        val hp = Profile.normPoint(btn[0], btn[1], backend.screenW, backend.screenH)
        val maxHold = profile.timing("heat_max_hold_s", 2.6)
        val fullBar = profile.timing("heat_full_bar_s", 0.0)
        val barRoi = Profile.normRect(profile.roiNorm("heat_bar"), initialFrame.cols(), initialFrame.rows())
        val barH = max(1, barRoi[3] - barRoi[1])
        val frac = (barRoi[3].toDouble() - goalY) / barH
        val f = max(0.05, min(1.0, frac))
        val lead = profile.timing("heat_release_lead_s", 0.0)
        if (fullBar > 0.0) {
            val target = max(0.05, min(maxHold, f * fullBar - lead))
            val t0 = System.nanoTime()
            backend.hold(hp[0], hp[1], (target * 1000).toLong())
            val held = (System.nanoTime() - t0) / 1e9
            log(String.format("Heat minigame (timed): goal_y=%d frac=%.3f target=%.3fs held=%.3fs", goalY, f, target, held))
            return
        }
        // Non-timed fallback: press and wait for the fill to reach the mark.
        val t0 = System.nanoTime()
        backend.touchDown(hp[0], hp[1])
        var reached = false
        try {
            while ((System.nanoTime() - t0) / 1e9 < maxHold) {
                val f2 = backend.capture()
                if (detector.isHeatReached(f2, goalY)) { reached = true; break }
            }
        } finally {
            backend.touchUp()
        }
        log("Heat minigame: goal_y=$goalY reached=$reached")
    }
}

class FoamController(
    val backend: Backend,
    val detector: ScreenDetector,
    val profile: Profile,
    val log: (String) -> Unit,
) {
    fun run(initialFrame: Mat) {
        val fh = initialFrame.rows()
        val btn = profile.buttonNorm("minigame_hold")
        val hp = Profile.normPoint(btn[0], btn[1], backend.screenW, backend.screenH)
        val maxWait = profile.timing("foam_max_wait_s", 4.0)
        val tapHold = profile.timing("foam_tap_hold_s", 0.045)
        val tolPx = profile.thr("foam_tolerance_norm_y", 0.0166) * fh
        val velLead = profile.thr("foam_velocity_lead", 0.8)
        val maxStep = max(8.0, 26.0 * fh / 1080.0)

        val start = System.nanoTime()
        var prevY: Double? = null
        var frame = initialFrame
        while ((System.nanoTime() - start) / 1e9 < maxWait) {
            val m = detector.matcher(frame)
            if (detector.store.has("foam") && m.score("foam") <= 0.56) break
            val reading = detector.detectFoamState(frame, m)
            if (reading != null) {
                val arrowY = reading.arrowY
                val goalY = reading.zoneCenterY
                val speed = if (prevY == null) 0.0 else (arrowY - prevY!!).coerceIn(-maxStep, maxStep)
                prevY = arrowY
                val predicted = arrowY + speed * velLead
                if (abs(predicted - goalY) < tolPx) {
                    backend.hold(hp[0], hp[1], (tapHold * 1000).toLong())
                    log(String.format("Foam minigame triggered: arrow_y=%.1f goal_y=%.1f elapsed=%.2fs", arrowY, goalY, (System.nanoTime() - start) / 1e9))
                    return
                }
            }
            frame = backend.capture()
        }
        log("Foam minigame: not triggered (arrow_y=$prevY)")
    }
}
