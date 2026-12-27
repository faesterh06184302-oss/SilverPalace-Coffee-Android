package com.silverpalace.coffee

import org.opencv.core.Mat

enum class NavStage(val v: String) {
    COFFEEHOUSE("coffeehouse"), OVERWORLD("overworld"), MAIN_MENU("main_menu"), CITY("city"),
    HUB("hub"), MAP("map"), APPROACH("approach"), INTERACT("interact"), LOADING("loading"), UNKNOWN("unknown");
}

class NavResult(val arrived: Boolean, val reason: String, val steps: Int, val elapsedS: Double,
                val lastStage: NavStage, val history: List<String>)

class CoffeeNavigator(
    val backend: Backend,
    val profile: Profile,
    val templates: TemplateStore,
    val log: (String) -> Unit,
    val stopRequested: () -> Boolean,
) {
    private val nav = profile.navigation
    private val matchThreshold = if (nav.has("match_threshold")) nav.getDouble("match_threshold") else 0.8
    private val maxSteps = if (nav.has("max_steps")) nav.getInt("max_steps") else 40
    private val timeoutS = if (nav.has("timeout_s")) nav.getDouble("timeout_s") else 120.0
    private val settleS = if (nav.has("settle_s")) nav.getDouble("settle_s") else 1.2
    private val loadingWaitS = if (nav.has("loading_wait_s")) nav.getDouble("loading_wait_s") else 1.5
    private val transitionTimeoutS = if (nav.has("transition_timeout_s")) nav.getDouble("transition_timeout_s") else 5.0
    private val unknownGraceS = if (nav.has("unknown_grace_s")) nav.getDouble("unknown_grace_s") else 8.0
    private val interactConfirmFrames = if (nav.has("interact_confirm_frames")) nav.getInt("interact_confirm_frames") else 2
    private val maxInteractAttempts = if (nav.has("max_interact_attempts")) nav.getInt("max_interact_attempts") else 3
    private val walkStepsPerTier = if (nav.has("walk_steps_per_tier")) nav.getInt("walk_steps_per_tier") else 2
    private val maxWalkSteps = if (nav.has("max_walk_steps")) nav.getInt("max_walk_steps") else 12

    private val detectOrder = listOf(
        NavStage.COFFEEHOUSE, NavStage.INTERACT, NavStage.MAP, NavStage.APPROACH,
        NavStage.HUB, NavStage.CITY, NavStage.MAIN_MENU, NavStage.OVERWORLD, NavStage.LOADING,
    )

    private val defaultTemplates = mapOf(
        "coffeehouse" to "nav_coffeehouse", "interact" to "nav_interact_prompt",
        "map" to "nav_fast_travel", "approach" to "nav_coffee_marker",
        "hub" to "nav_hub", "city" to "nav_city", "main_menu" to "nav_main_menu",
        "overworld" to "nav_overworld_hud", "loading" to "nav_loading",
    )

    private val stageButton = mapOf(
        NavStage.OVERWORLD to "menu_button", NavStage.MAIN_MENU to "city_trends",
        NavStage.CITY to "universal_affairs", NavStage.HUB to "coffee_card",
        NavStage.MAP to "fast_travel", NavStage.INTERACT to "interact_button",
    )

    private fun stageTemplate(stage: NavStage): String {
        val tmpl = nav.optJSONObject("templates")
        if (tmpl != null && tmpl.has(stage.v)) return tmpl.getString(stage.v)
        return defaultTemplates[stage.v] ?: ""
    }

    private fun stageRoi(stage: NavStage, frame: Mat): IntArray? {
        val rois = nav.optJSONObject("rois") ?: return null
        if (!rois.has(stage.v)) return null
        val a = rois.getJSONArray(stage.v)
        val norm = doubleArrayOf(a.getDouble(0), a.getDouble(1), a.getDouble(2), a.getDouble(3))
        return Profile.normRect(norm, frame.cols(), frame.rows())
    }

    fun observe(frame: Mat): NavStage {
        for (stage in detectOrder) {
            val key = stageTemplate(stage)
            if (key.isEmpty() || !templates.has(key)) continue
            val res = templates.match(frame, key, stageRoi(stage, frame))
            if (res != null && res.score >= matchThreshold) return stage
        }
        return NavStage.UNKNOWN
    }

    private fun tapNorm(name: String, label: String = name) {
        val b = profile.navButtonNorm(name)
        val p = Profile.normPoint(b[0], b[1], backend.screenW, backend.screenH)
        log("tap $label at (${p[0]}, ${p[1]})")
        backend.tap(p[0], p[1])
    }

    private fun walkForward(completedSteps: Int) {
        val tiersArr = nav.optJSONArray("walk_drag_tiers_s")
        val tiers = if (tiersArr != null) DoubleArray(tiersArr.length()) { tiersArr.getDouble(it) } else doubleArrayOf(0.25, 0.35, 0.45)
        val tierIdx = minOf(tiers.size - 1, maxOf(0, completedSteps) / maxOf(1, walkStepsPerTier))
        val durS = tiers[tierIdx]
        val c = profile.navButtonNorm("joystick_center")
        val fw = profile.navButtonNorm("joystick_forward")
        val p1 = Profile.normPoint(c[0], c[1], backend.screenW, backend.screenH)
        val p2 = Profile.normPoint(fw[0], fw[1], backend.screenW, backend.screenH)
        log("joystick drag (${p1[0]},${p1[1]})->(${p2[0]},${p2[1]}) ${"%.2f".format(durS)}s")
        backend.swipe(p1[0], p1[1], p2[0], p2[1], (durS * 1000).toLong())
    }

    fun run(): NavResult {
        val start = nowS()
        val history = mutableListOf<String>()
        var steps = 0
        var walkSteps = 0
        var interactSeen = 0
        var interactTaps = 0
        var unknownSince: Double? = null
        var last = NavStage.UNKNOWN
        var pendingStage: NavStage? = null
        var pendingSince = 0.0

        fun done(arrived: Boolean, reason: String): NavResult =
            NavResult(arrived, reason, steps, nowS() - start, last, history)

        while (true) {
            val t = nowS()
            if (stopRequested()) return done(false, "stop requested")
            if (t - start > timeoutS) return done(false, "navigation timeout after ${timeoutS.toInt()}s")
            if (steps >= maxSteps) return done(false, "navigation exceeded $maxSteps steps")

            val frame = backend.capture()
            val stage = observe(frame)
            if (stage != last) {
                history.add(stage.v)
                log("nav stage: ${stage.v}")
            }
            last = stage

            if (pendingStage != null) {
                if (stage != pendingStage) {
                    pendingStage = null
                } else if (t - pendingSince < transitionTimeoutS) {
                    sleepS(settleS)
                    continue
                } else {
                    pendingStage = null
                }
            }

            when (stage) {
                NavStage.COFFEEHOUSE -> return done(true, "inside Coffeehouse")
                NavStage.UNKNOWN -> {
                    if (unknownSince == null) unknownSince = t
                    else if (t - unknownSince!! > unknownGraceS) return done(false, "screen not recognised; stopped without input")
                    sleepS(settleS)
                    continue
                }
                NavStage.LOADING -> { sleepS(loadingWaitS); continue }
                else -> {}
            }
            unknownSince = null

            if (stage != NavStage.APPROACH) walkSteps = 0

            if (stage == NavStage.INTERACT) {
                interactSeen++
                if (interactSeen < interactConfirmFrames) { sleepS(0.1); continue }
                if (interactTaps >= maxInteractAttempts) return done(false, "Coffeehouse entrance did not respond to interact; stopped")
                tapNorm("interact_button")
                interactTaps++
                interactSeen = 0
                steps++
                pendingStage = stage
                pendingSince = nowS()
                sleepS(settleS)
                continue
            }
            interactSeen = 0

            if (stage == NavStage.APPROACH) {
                if (walkSteps >= maxWalkSteps) return done(false, "interact prompt not found after $maxWalkSteps forward steps")
                walkForward(walkSteps)
                walkSteps++
                steps++
                sleepS(settleS)
                continue
            }

            val button = stageButton[stage]
            if (button == null) return done(false, "no action defined for stage ${stage.v}")
            tapNorm(button)
            steps++
            pendingStage = stage
            pendingSince = nowS()
            sleepS(settleS)
        }
    }
}
