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
