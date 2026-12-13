/*
 * Qodroid - Rootless Podman for Android
 * Copyright (C) 2024-2026 Podroid contributors
 */
package com.pxkf.qodroid.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The CPU picker must never offer a model that loses a henge boot path or is
 * dominated by a faster sibling:
 *   - SVE-capable (a710/a64fx/neoverse-v1/n2): henge classifies every SVE
 *     encoding as UNDEFINED (accel/henge/engine/core/classify.c), so the guest
 *     enables SVE as soon as it sees the bit and hangs before printing a single
 *     console line.
 *   - ARMv8.2+ (a55/a76/neoverse-n1): hang the Windows bootmgr, SIGILL a desktop
 *     Linux, and measured no faster than a53 even on headless Alpine.
 *   - Dominated (a35/a72): boot every guest like a53 but either are the slowest
 *     ARMv8.0 core (a35) or run measurably hotter for less throughput (a72,
 *     ~81 C vs a53's ~74 C at higher QEMU CPU%), so a53 wins their slot.
 * The models stay compiled into the QEMU binary, so this is a filter, not a
 * removal — what is left is the fast ARMv8.0 ladder plus qcom-oryon (qodroid's
 * own v8.0-based model that reports the host Snapdragon MIDR).
 */
class CpuModelSetsTest {

    private val sveModels = setOf("cortex-a710", "a64fx", "neoverse-v1", "neoverse-n2")

    private val armv82Models = setOf("cortex-a55", "cortex-a76", "neoverse-n1")

    private val dominatedModels = setOf("cortex-a35", "cortex-a72")

    @Test
    fun sveModelsAreClassifiedAsSve() {
        assertEquals(sveModels, ARM64_SVE_CPUS)
    }

    @Test
    fun armv82ModelsAreClassifiedAsArmv82() {
        assertEquals(armv82Models, ARM64_ARMV82_HENGE_CPUS)
    }

    @Test
    fun dominatedModelsAreClassifiedAsDominated() {
        assertEquals(dominatedModels, ARM64_DOMINATED_CPUS)
    }

    @Test
    fun selectableSetExcludesEverySveModel() {
        sveModels.forEach { model ->
            assertFalse("$model must not be offered", model in ARM64_SELECTABLE_CPUS)
        }
    }

    @Test
    fun selectableSetExcludesEveryArmv82Model() {
        armv82Models.forEach { model ->
            assertFalse("$model must not be offered", model in ARM64_SELECTABLE_CPUS)
        }
    }

    @Test
    fun selectableSetExcludesEveryDominatedModel() {
        dominatedModels.forEach { model ->
            assertFalse("$model must not be offered", model in ARM64_SELECTABLE_CPUS)
        }
    }

    @Test
    fun selectableSetIsExactlyTheFastArmv80Ladder() {
        // qcom-oryon is the qodroid custom model: a v8.0 (a57) base with the
        // host Snapdragon MIDR. Same ISA and measured the same speed as a57, so
        // it belongs on this ladder rather than in the filtered sets above.
        val expected = setOf(
            "cortex-a53", "cortex-a57", "qcom-oryon",
        )
        assertEquals(expected, ARM64_SELECTABLE_CPUS)
    }

    @Test
    fun hengePoolIsTheSelectableSet() {
        assertEquals(ARM64_SELECTABLE_CPUS, ARM64_ALPINE_HENGE_CPUS)
    }

    @Test
    fun everySelectableModelIsStillCompiledIntoTheBinary() {
        assertTrue(ARM64_VIRT_CPUS.containsAll(ARM64_SELECTABLE_CPUS))
    }
}
