package org.bolusai.next.ui

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.bolusai.backup.BackupInspection
import org.bolusai.backup.BackupSummary
import org.bolusai.backup.RestoreOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ADR 0070: Ajustes → Datos asks for the dates of the copy once. Found on the Pixel: a phone with no copy yet kept
 * the dates empty, so a screen that asked again whenever they were empty repainted without end.
 */
class LocalBackupModelTest {
    private class NoCopyYet : LocalBackupOperations {
        val reads = AtomicInteger()
        override fun lastExportEpochMs(): Long? { reads.incrementAndGet(); return null }
        override fun restoredFromEpochMs(): Long? = null
        override fun export(out: OutputStream, nowEpochMs: Long): BackupSummary = error("not used")
        override fun inspect(open: () -> InputStream): BackupInspection = error("not used")
        override fun occupied(): List<String> = emptyList()
        override fun restore(open: () -> InputStream): RestoreOutcome = error("not used")
    }

    @Test fun aPhoneWithNoCopyYetIsReadOnceAndSaysSo() {
        val operations = NoCopyYet()
        val model = LocalBackupModel(operations)
        assertFalse(model.loadRequested)
        val done = CountDownLatch(1)
        val repaints = AtomicInteger()
        // What the screen does on every repaint: ask only while nothing has been asked.
        model.changed = { repaints.incrementAndGet(); if (!model.loadRequested) model.load(); done.countDown() }
        model.load()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(model.loadRequested)
        assertNull(model.view.lastExportEpochMs)
        assertFalse(model.view.busy)
        Thread.sleep(200)
        assertEquals(1, operations.reads.get())
        assertEquals(1, repaints.get())
    }
}
