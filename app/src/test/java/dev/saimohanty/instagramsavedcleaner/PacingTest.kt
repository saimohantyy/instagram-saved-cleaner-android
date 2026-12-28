package dev.saimohanty.instagramsavedcleaner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PacingTest {
    @Test fun safeModeIsDefaultPacing() { assertEquals(1200, Pacing.SAFE_MS) }
    @Test fun failureBackoffFloor() {
        assertEquals(3000, Pacing.failureDelayMs(Pacing.SAFE_MS))
        assertEquals(5000, Pacing.failureDelayMs(5000))
    }
    @Test fun blocksAfterFiveFailures() {
        assertFalse(Pacing.shouldBlock(4)); assertTrue(Pacing.shouldBlock(5))
    }
    @Test fun instagramHostAllowlist() {
        assertTrue(Pacing.isInstagramHost("www.instagram.com"))
        assertTrue(Pacing.isInstagramHost("instagram.com"))
        assertFalse(Pacing.isInstagramHost("instagram.com.evil.example"))
        assertFalse(Pacing.isInstagramHost("evilinstagram.com"))
        assertFalse(Pacing.isInstagramHost(null))
    }
}

class RatingPromptTest {
    @org.junit.Test fun triggersMatchExtension() {
        val now = 1_000_000_000_000L
        org.junit.Assert.assertFalse(RatingPrompt.shouldShow(1, 500, 100, 0, 0, 0, now))
        org.junit.Assert.assertTrue(RatingPrompt.shouldShow(2, 100, 50, 0, 0, 0, now))
        org.junit.Assert.assertTrue(RatingPrompt.shouldShow(2, 150, 10, 0, 0, 0, now))
        org.junit.Assert.assertFalse(RatingPrompt.shouldShow(2, 150, 10, 2, 0, 0, now))
        org.junit.Assert.assertFalse(RatingPrompt.shouldShow(2, 150, 10, 0, now - 1000, 0, now))
        org.junit.Assert.assertFalse(RatingPrompt.shouldShow(2, 150, 10, 0, 0, now - 1000, now))
    }
}

class UiRulesTest {
    @org.junit.Test fun selectAllToggle() {
        org.junit.Assert.assertFalse(UiRules.allSelected(0, 0))
        org.junit.Assert.assertFalse(UiRules.allSelected(108, 120))
        org.junit.Assert.assertTrue(UiRules.allSelected(120, 120))
    }
    @org.junit.Test fun runLock() {
        org.junit.Assert.assertFalse(UiRules.canStart(true, true))
        org.junit.Assert.assertFalse(UiRules.canStart(false, false))
        org.junit.Assert.assertTrue(UiRules.canStart(false, true))
        org.junit.Assert.assertFalse(UiRules.tabEnabled(true, 0))
        org.junit.Assert.assertTrue(UiRules.tabEnabled(true, 1))
        org.junit.Assert.assertFalse(UiRules.tabEnabled(true, 2))
        org.junit.Assert.assertTrue(UiRules.tabEnabled(false, 2))
    }
}

class RunMachineTest {
    @org.junit.Test fun backgroundRunLifecycle() {
        var p = RunMachine.Phase.IDLE
        p = RunMachine.next(p, "started"); org.junit.Assert.assertTrue(RunMachine.isActive(p))
        p = RunMachine.next(p, "paused"); org.junit.Assert.assertEquals(RunMachine.Phase.PAUSED, p)
        p = RunMachine.next(p, "resumed"); org.junit.Assert.assertEquals(RunMachine.Phase.RUNNING, p)
        p = RunMachine.next(p, "finished"); org.junit.Assert.assertTrue(RunMachine.isTerminal(p))
        org.junit.Assert.assertFalse(RunMachine.isActive(p))
    }
    @org.junit.Test fun terminalStates() {
        listOf("cancelled", "blocked", "error").forEach {
            org.junit.Assert.assertTrue(RunMachine.isTerminal(RunMachine.next(RunMachine.Phase.RUNNING, it)))
        }
    }
}
