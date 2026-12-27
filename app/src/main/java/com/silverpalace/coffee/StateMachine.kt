package com.silverpalace.coffee

import org.opencv.core.Mat

enum class CoffeeMode { QUICK, PEAK }

enum class StopReason {
    COMPLETED, MAX_ROUNDS, OUT_OF_FREE_TIME, STALL_TIMEOUT, RETRY_LIMIT,
    UNCONFIRMED_SELECTION, UNRECOGNIZED_STATE, OP_LIMIT, INTERRUPTED
}

class EngineConfig(
    var mode: CoffeeMode = CoffeeMode.QUICK,
    var maxRounds: Int? = null,
    var fastCups: Int = 5,
    var fastLevel: Int = 6,
    var quickAutoLevel: Boolean = false,
    var maxOpsPerRound: Int = 3500,
)

class RunSummary(
    val mode: CoffeeMode, val stopReason: StopReason, val message: String,
    val roundsStarted: Int, val claims: Int, val cupsCompleted: Int,
)

class EngineState {
    var stage: String = "menu"
    var targetLevel: Int? = null
    var roundsStarted: Int = 0
    var claims: Int = 0
    var cupsInRound: Int = 0
    var totalCups: Int = 0
    var finishedPeakRuns: Int = 0
    val planned = HashMap<Int, List<Int>>()
    var pendingTileStep: Int? = null
    var pendingTileIndex: Int? = null
    var pendingTileUntil: Double = 0.0
    var tileClicks: Int = 0
    var resets: Int = 0
    var retries: Int = 0
    var peakFails: Int = 0
    var quitting: Boolean = false
    var quitAttempts: Int = 0
    var quitAt: Double = 0.0
    var ending: Boolean = false
    var startedAt: Double = 0.0
    var claimAt: Double = 0.0
    var lastProgressAt: Double = 0.0
    var ops: Int = 0
    var actionsSent: Int = 0
}

/** Port of sp_coffee/engine/state_machine.py (QUICK + PEAK modes). */
class CoffeeEngine(
    val backend: Backend,
    val detector: ScreenDetector,
    val profile: Profile,
    val config: EngineConfig,
    val stopRequested: () -> Boolean,
    val log: (String) -> Unit,
) {
    private val heat = HeatController(backend, detector, profile, log)
    private val foam = FoamController(backend, detector, profile, log)

    private fun summary(state: EngineState, reason: StopReason, message: String): RunSummary =
        RunSummary(config.mode, reason, message, state.roundsStarted, state.claims, state.totalCups)

    private fun resetRoundPlayState(state: EngineState) {
        state.cupsInRound = 0
        state.quitting = false
        state.quitAttempts = 0
        state.quitAt = 0.0
        state.ending = false
        state.planned.clear()
        state.pendingTileStep = null
        state.pendingTileIndex = null
        state.pendingTileUntil = 0.0
        state.tileClicks = 0
        state.resets = 0
    }

    private fun tapButton(state: EngineState, name: String) {
        val b = profile.buttonNorm(name)
        val p = Profile.normPoint(b[0], b[1], backend.screenW, backend.screenH)
        backend.tap(p[0], p[1])
        state.actionsSent++
        log("tap $name (${p[0]},${p[1]})")
    }

    private fun tapPoint(state: EngineState, x: Int, y: Int, label: String) {
        backend.tap(x, y)
        state.actionsSent++
        log("tap $label (${x},${y})")
    }

    fun run(): RunSummary {
        val state = EngineState()
        state.lastProgressAt = nowS()
        val pollS = profile.timing("poll_interval_s", 0.05)
        val stallTimeout = profile.timing("screen_stall_timeout_s", 28.0)
        var lastStatusLog = 0.0
        try {
            while (true) {
                if (stopRequested()) return summary(state, StopReason.INTERRUPTED, "Stop requested by caller.")
                state.ops++
                if (state.ops > config.maxOpsPerRound) return summary(state, StopReason.OP_LIMIT, "Per-round operation limit reached.")

                sleepS(pollS)
                val frame = backend.capture()
                val t = nowS()

                if (t - state.lastProgressAt > stallTimeout) {
                    return summary(state, StopReason.STALL_TIMEOUT, "Timed out waiting for UI transition (${stallTimeout.toInt()}s).")
                }
                val m = detector.matcher(frame)

                if (t - lastStatusLog > 2.0) {
                    lastStatusLog = t
                    log(String.format(
                        "status: stage=%s beans=%.2f mix=%.2f heat=%.2f foam=%.2f next=%.2f peak=%.2f peakstart=%.2f done=%.2f rating=%.2f claim3=%.2f again=%.2f cups=%d",
                        state.stage, m.score("beans"), m.score("mix"), m.score("heat"), m.score("foam"),
                        m.score("next"), m.score("peak"), m.score("peakstart"), m.score("done"), m.score("rating"),
                        m.score("claim3"), m.score("again"), state.totalCups))
                }

                if (config.mode == CoffeeMode.PEAK) {
                    val res = stepPeak(state, frame, m)
                    if (res is RunSummary) return res
                    if (res == true) continue
                }

                if (config.mode == CoffeeMode.QUICK) {
                    val res = stepDailyMenu(state, frame, m)
                    if (res is RunSummary) return res
                    if (res == true) continue

                    val res2 = stepDailyRetry(state, frame, m)
                    if (res2 is RunSummary) return res2
                    if (res2 == true) continue
                }

                val res3 = stepLoopReward(state, frame, m)
                if (res3 is RunSummary) return res3
                if (res3 == true) continue

                val res4 = stepPlay(state, frame, m)
                if (res4 is RunSummary) return res4
            }
        } finally {
            try { backend.touchUp() } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------ peak
    private fun stepPeak(state: EngineState, frame: Mat, m: FrameMatcher): Any? {
        val onMenu = m.score("peak") > 0.85 && m.score("peakstart") > 0.85

        if (m.score("done") > 0.80 && m.score("rating") > 0.80) {
            sleepS(0.5)
            val fresh = backend.capture()
            if (detector.matcher(fresh).score("done") < 0.80) return true
            if (state.stage != "after") {
                state.finishedPeakRuns++
                log("peak done (finished_peak_runs=${state.finishedPeakRuns})")
            }
            tapButton(state, "done_continue")
            state.stage = "after"
            state.planned.clear()
            state.lastProgressAt = nowS()
            sleepS(1.2)
            return true
        }

        if (state.stage == "after" && onMenu) { state.stage = "menu"; return true }

        if (state.stage == "after" && m.score("daily") > 0.79) {
            tapButton(state, "peak_tab")
            state.lastProgressAt = nowS()
            sleepS(1.2)
            return true
        }

        if (state.stage == "menu") {
            if (!onMenu) {
                if (state.roundsStarted == 0 && (m.score("beans") > 0.78 || m.score("mix") > 0.78)) {
                    state.roundsStarted = 1
                    state.stage = "play"
                    state.targetLevel = 7
                    state.startedAt = nowS()
                    state.lastProgressAt = nowS()
                    return true
                }
                if (state.roundsStarted == 0 && m.score("claim3") > 0.75) {
                    state.roundsStarted = 1
                    state.stage = "after"
                    state.targetLevel = 7
                    return true
                }
                if (state.roundsStarted == 0 && m.score("daily") > 0.79) {
                    tapButton(state, "peak_tab")
                    state.lastProgressAt = nowS()
                    sleepS(1.2)
                    return true
                }
                return true
            }
            if (config.maxRounds != null && state.roundsStarted >= config.maxRounds!!) {
                return summary(state, StopReason.MAX_ROUNDS, "Reached max_rounds=${config.maxRounds} in peak mode.")
            }
            sleepS(0.5)
            val fresh = backend.capture()
            val fm = detector.matcher(fresh)
            if (!(fm.score("peak") > 0.85 && fm.score("peakstart") > 0.85)) return true
            if (detector.store.has("two") && fm.score("two") < 0.90) {
                return summary(state, StopReason.UNRECOGNIZED_STATE, "Peak start screen cost badge mismatch; stopped safely.")
            }
            state.roundsStarted++
            tapButton(state, "start_peak")
            state.targetLevel = 7
            state.stage = "play"
            state.ops = 0
            resetRoundPlayState(state)
            state.startedAt = nowS()
            state.lastProgressAt = nowS()
            sleepS(2.0)
            return true
        }

        if (onMenu && state.stage == "play") {
            if (nowS() - state.startedAt > 6.0) {
                return summary(state, StopReason.OUT_OF_FREE_TIME, "Still on Peak menu after tapping Start (likely out of Free Time).")
            }
            return true
        }

        if (state.stage == "play" || state.stage == "after") {
            if ((m.score("failed") > 0.84 || m.score("again") > 0.78) && m.score("claim3") <= 0.75) {
                sleepS(1.0)
                val fresh = backend.capture()
                val fm = detector.matcher(fresh)
                if (fm.score("claim3") > 0.75) return true
                if (fm.score("failed") > 0.84 && fm.score("exit") > 0.80 && state.peakFails < 2) {
                    state.peakFails++
                    tapButton(state, "exit_settlement")
                    state.stage = "menu"
                    state.planned.clear()
                    state.lastProgressAt = nowS()
                    sleepS(1.5)
                    return true
                }
                return summary(state, StopReason.OUT_OF_FREE_TIME, "No claimable rewards on settlement screen. Claims: ${state.claims}.")
            }
        }
        return null
    }

    // ------------------------------------------------------------ quick daily menu
    private fun stepDailyMenu(state: EngineState, frame: Mat, m: FrameMatcher): Any? {
        if (m.score("daily") <= 0.79) return null
        val isQuick = config.mode == CoffeeMode.QUICK
        if (state.stage == "play" && isQuick && state.quitting) {
            return summary(state, StopReason.UNRECOGNIZED_STATE, "Returned to Daily menu without reward screen after quick exit. Claims: ${state.claims}.")
        }
        if (state.stage == "play") {
            return summary(state, StopReason.OUT_OF_FREE_TIME, "Returned to Daily list without confirming reward (possible lack of Free Time).")
        }

        if (isQuick && detector.store.has("quick_stage") && m.score("quick_stage") > 0.78 && m.score("start") > 0.78) {
            if (config.maxRounds != null && state.roundsStarted >= config.maxRounds!!) {
                return summary(state, StopReason.MAX_ROUNDS, "Reached max_rounds=${config.maxRounds}.")
            }
            state.targetLevel = config.fastLevel
            state.roundsStarted++
            tapButton(state, "start_daily")
            state.stage = "play"
            state.ops = 0
            resetRoundPlayState(state)
            state.lastProgressAt = nowS()
            sleepS(1.5)
            return true
        }

        val levels = detector.detectDailyLevels(frame)
        if (levels.isEmpty()) return true

        if (state.targetLevel == null) {
            sleepS(0.5)
            val fresh = backend.capture()
            if (detector.matcher(fresh).score("daily") <= 0.79) return true
            val levels2 = detector.detectDailyLevels(fresh)
            if (levels2.isEmpty()) return true

            if (isQuick) {
                var quickLevel = config.fastLevel
                if (levels2.size <= quickLevel) {
                    if (config.quickAutoLevel && levels2.isNotEmpty()) {
                        quickLevel = levels2.size - 1
                        log("Quick target stage ${config.fastLevel} is locked; falling back to last unlocked stage $quickLevel.")
                    } else {
                        return summary(state, StopReason.UNRECOGNIZED_STATE,
                            "Quick target stage index ${config.fastLevel} is not unlocked (visible=${levels2.size}).")
                    }
                }
                state.targetLevel = quickLevel
                val n = profile.dailyLevelClickNorm(quickLevel)
                val p = Profile.normPoint(n[0], n[1], backend.screenW, backend.screenH)
                tapPoint(state, p[0], p[1], "daily_level_$quickLevel")
                state.lastProgressAt = nowS()
                sleepS(0.75)
                return true
            }
            return true
        }

        val target = state.targetLevel!!
        if (m.score("start") > 0.78 && levels.size > target) {
            if (!detector.isDailyLevelActive(frame, target)) return true
            if (config.maxRounds != null && state.roundsStarted >= config.maxRounds!!) {
                return summary(state, StopReason.MAX_ROUNDS, "Reached max_rounds=${config.maxRounds}.")
            }
            state.roundsStarted++
            tapButton(state, "start_daily")
            state.stage = "play"
            state.ops = 0
            resetRoundPlayState(state)
            state.lastProgressAt = nowS()
            sleepS(1.5)
        }
        return true
    }

    private fun stepDailyRetry(state: EngineState, frame: Mat, m: FrameMatcher): Any? {
        val isQuick = config.mode == CoffeeMode.QUICK
        if (state.stage == "play" && m.score("failed") > 0.84 && (!isQuick || m.score("claim3") <= 0.75) && m.score("again") > 0.84) {
            if (state.retries >= 2) {
                return summary(state, StopReason.RETRY_LIMIT, "Failed shift retry limit reached.")
            }
            state.retries++
            resetRoundPlayState(state)
            if (isQuick) state.ops = 0
            tapButton(state, "retry_again")
            state.lastProgressAt = nowS()
            sleepS(1.5)
            return true
        }
        return null
    }

    // ------------------------------------------------------------ reward / claim
    private fun stepLoopReward(state: EngineState, frame: Mat, m: FrameMatcher): Any? {
        if ((state.stage == "play" || state.stage == "after") && m.score("claim3") > 0.75) {
            sleepS(0.5)
            val fresh = backend.capture()
            if (detector.matcher(fresh).score("claim3") <= 0.75) return true
            if (detector.isCostRed(fresh)) {
                log("Detected red Free Time cost text -> stopping before claim.")
                return summary(state, StopReason.OUT_OF_FREE_TIME,
                    "Free Time insufficient (red cost indicator). Stopped safely with ${state.claims} claims.")
            }
            tapButton(state, "claim_reward_3btn")
            state.stage = "claim"
            state.claimAt = nowS()
            state.lastProgressAt = nowS()
            sleepS(1.2)
            return true
        }

        if (state.stage == "claim" && m.score("claim3") > 0.75) {
            if (nowS() - state.claimAt > 5.0) {
                return summary(state, StopReason.OUT_OF_FREE_TIME,
                    "Claim button did not transition (likely out of Free Time). Claims: ${state.claims}.")
            }
            return true
        }

        if (state.stage == "claim" && m.score("exit") > 0.80 && m.score("again") > 0.78) {
            sleepS(0.4)
            val fresh = backend.capture()
            val fm = detector.matcher(fresh)
            if (fm.score("exit") < 0.80 || fm.score("again") < 0.78 || fm.score("claim3") > 0.75) return true

            state.claims++
            state.peakFails = 0
            state.retries = 0
            state.ops = 0

            if (config.maxRounds != null && state.claims >= config.maxRounds!!) {
                tapButton(state, "exit_settlement")
                return summary(state, StopReason.MAX_ROUNDS,
                    "Completed ${state.claims} claimed rounds (max_rounds=${config.maxRounds}).")
            }
            state.roundsStarted++
            state.targetLevel = if (config.mode == CoffeeMode.PEAK) 7 else config.fastLevel
            tapButton(state, "retry_again")
            state.stage = "play"
            resetRoundPlayState(state)
            state.startedAt = nowS()
            state.lastProgressAt = nowS()
            sleepS(1.5)
            return true
        }
        return null
    }

    // ------------------------------------------------------------ in-shift play
    private fun stepPlay(state: EngineState, frame: Mat, m: FrameMatcher): Any? {
        if (state.stage != "play") {
            if (state.roundsStarted == 0 && (m.score("beans") > 0.78 || m.score("mix") > 0.78)) {
                state.roundsStarted = 1
                state.stage = "play"
                state.targetLevel = if (config.mode == CoffeeMode.QUICK) config.fastLevel else 0
                state.lastProgressAt = nowS()
            } else {
                return null
            }
        }

        if (m.score("reset") > 0.84) {
            tapButton(state, "confirm_reset")
            state.planned.clear()
            sleepS(0.3)
            return true
        }

        if (state.quitting) {
            val t = nowS()
            if (m.score("endrun") > 0.80) {
                tapButton(state, "confirm_end_run")
                state.ending = true
                state.lastProgressAt = t
                sleepS(1.2)
                return true
            }
            if (state.ending) return true
            if (m.score("paused") > 0.75) {
                tapButton(state, "exit_business")
                state.quitAt = t
                state.lastProgressAt = t
                sleepS(1.0)
                return true
            }
            if (t - state.quitAt > 2.5) {
                if (state.quitAttempts >= 4) {
                    return summary(state, StopReason.UNRECOGNIZED_STATE, "Quick mode could not open pause/exit menu after 4 attempts.")
                }
                state.quitAttempts++
                tapButton(state, "pause_button")
                state.quitAt = t
            }
            return true
        }

        val beansThr = profile.thr("beans_step_match", 0.78)
        val mixThr = profile.thr("mix_step_match", 0.78)
        val step = when {
            m.score("beans") > beansThr -> 0
            m.score("mix") > mixThr -> 1
            else -> -1
        }
        if (step < 0) {
            if (m.score("heat") > 0.75) {
                heat.run(frame)
                state.lastProgressAt = nowS()
                sleepS(1.8)
            } else if (m.score("foam") > 0.69) {
                foam.run(frame)
                state.lastProgressAt = nowS()
                sleepS(0.75)
            }
            return true
        }

        if (config.mode == CoffeeMode.QUICK && state.cupsInRound >= config.fastCups) {
            state.quitting = true
            return true
        }

        if (!state.planned.containsKey(step)) {
            val order = detector.detectOrder(frame, step)
            if (order != null) state.planned[step] = order
        }
        val items = state.planned[step] ?: return true

        if (state.pendingTileStep != step) {
            state.pendingTileStep = null
            state.pendingTileIndex = null
            state.pendingTileUntil = 0.0
        }

        val got = detector.detectSelectedTiles(frame, step) ?: return true

        if (state.pendingTileIndex != null && got.contains(state.pendingTileIndex!!)) {
            state.pendingTileStep = null
            state.pendingTileIndex = null
            state.pendingTileUntil = 0.0
        }

        if (got.any { !items.contains(it) }) {
            state.pendingTileStep = null
            state.pendingTileIndex = null
            state.pendingTileUntil = 0.0
            if (state.resets >= 3) {
                return summary(state, StopReason.UNCONFIRMED_SELECTION, "Too many consecutive order resets; stopping safely.")
            }
            val btn = when {
                m.score("redo4") > 0.68 -> "redo_4"
                m.score("redo") > 0.68 -> "redo"
                else -> "redo_default"
            }
            if (profile.buttons.has(btn)) tapButton(state, btn)
            state.resets++
            sleepS(0.35)
            return true
        }

        val missing = items.filter { !got.contains(it) }
        if (missing.isNotEmpty()) {
            val t = nowS()
            if (state.pendingTileIndex != null && t < state.pendingTileUntil) return true
            state.tileClicks++
            if (state.tileClicks > 9) {
                return summary(state, StopReason.UNCONFIRMED_SELECTION, "Could not confirm tile selection after 9 taps.")
            }
            val c = profile.tileCenterNorm(missing[0])
            val p = Profile.normPoint(c[0], c[1], backend.screenW, backend.screenH)
            tapPoint(state, p[0], p[1], "tile_${step}_${missing[0]}")
            sleepS(profile.timing("after_tile_tap_s", 0.04))
            state.pendingTileStep = step
            state.pendingTileIndex = missing[0]
            state.pendingTileUntil = nowS() + profile.timing("selection_confirm_timeout_s", 0.45)
            return true
        }

        if (detector.isNextReady(frame, m)) {
            state.tileClicks = 0
            tapButton(state, "next_step")
            if (step == 1) {
                state.cupsInRound++
                state.totalCups++
            }
            state.planned.clear()
            state.pendingTileStep = null
            state.pendingTileIndex = null
            state.pendingTileUntil = 0.0
            state.resets = 0
            state.lastProgressAt = nowS()
            if (step == 0) {
                sleepS(profile.timing("after_next_step0_s", 0.35))
            } else {
                val fastStep1 = (state.targetLevel ?: 0) >= 4
                sleepS(profile.timing(if (fastStep1) "after_next_step1_fast_s" else "after_next_step1_slow_s", 0.55))
            }
        }
        return true
    }
}
