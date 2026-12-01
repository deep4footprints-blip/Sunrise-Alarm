package com.deep.sunrisealarm

import kotlin.math.sqrt

/**
 * Real-time step detection from the raw accelerometer (~50 Hz).
 *
 * Why not Android's step sensor: it waits for ~10 steps of steady walking before it reports
 * anything, then delivers counts in batches every few seconds. That feels broken in a
 * groggy 1-minute walk.
 *
 * Method:
 *  1. magnitude of acceleration, minus a slow-moving gravity baseline = movement signal
 *  2. light smoothing
 *  3. a step = the signal rises above HIGH and falls back below LOW (hysteresis),
 *     with a peak in a walking-like range (rejects tiny bumps and violent shaking)
 *  4. a step is credited only inside a rhythm: steps 380–1500 ms apart. The first
 *     3 steps of a new rhythm are held and then credited together, so turning over in
 *     bed or a single jolt never counts.
 */
class StepCounter(private val onStep: (Int) -> Unit) {

    private var gravity = 9.81f
    private var smooth = 0f
    private var above = false
    private var peak = 0f
    private var lastStepAt = 0L
    private var pendingRun = 0      // steps seen in the current rhythm but not yet credited
    private var runConfirmed = false
    var total = 0
        private set

    companion object {
        private const val HIGH = 0.8f        // m/s² above baseline to start a step
        private const val LOW = 0.2f         // must fall below this to end it
        private const val MIN_PEAK = 0.9f
        private const val MAX_PEAK = 14f     // harder than this = shaking, not walking
        private const val MIN_GAP_MS = 380L
        private const val MAX_GAP_MS = 1500L
        private const val CONFIRM_STEPS = 3
    }

    fun onSample(x: Float, y: Float, z: Float, tMs: Long) {
        val m = sqrt(x * x + y * y + z * z)
        gravity = 0.97f * gravity + 0.03f * m
        val d = m - gravity
        smooth = 0.5f * smooth + 0.5f * d

        if (!above && smooth > HIGH) {
            above = true
            peak = smooth
        } else if (above) {
            if (smooth > peak) peak = smooth
            if (smooth < LOW) {
                above = false
                if (peak in MIN_PEAK..MAX_PEAK) registerStep(tMs)
            }
        }
    }

    private fun registerStep(t: Long) {
        val gap = if (lastStepAt == 0L) Long.MAX_VALUE else t - lastStepAt
        if (gap < MIN_GAP_MS) return // too fast to be a step
        lastStepAt = t
        if (gap > MAX_GAP_MS) {
            // rhythm broken (or first step): start a new run
            runConfirmed = false
            pendingRun = 0
        }

        if (runConfirmed) {
            total += 1
            onStep(total)
        } else {
            pendingRun += 1
            if (pendingRun >= CONFIRM_STEPS) {
                total += pendingRun
                pendingRun = 0
                runConfirmed = true
                onStep(total)
            }
        }
    }
}
