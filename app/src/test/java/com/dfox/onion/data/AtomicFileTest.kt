package com.dfox.onion.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AtomicFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun writesTheNewContentAndLeavesNoTempFile() {
        val target = File(tmp.root, "p.json")
        AtomicFile.write(target, "one".toByteArray())
        AtomicFile.write(target, "two".toByteArray())
        assertArrayEquals("two".toByteArray(), target.readBytes())
        assertFalse(File(tmp.root, "p.json.tmp").exists())
    }

    @Test fun aFailedSaveLeavesThePreviousFileIntact() {
        val target = File(tmp.root, "p.json")
        AtomicFile.write(target, "saved version".toByteArray())
        // Make the temp file impossible to create: a non-empty directory sits where it must go.
        val blocker = File(tmp.root, "p.json.tmp").apply { mkdirs() }
        File(blocker, "in-the-way").writeText("x")
        assertThrows(IOException::class.java) { AtomicFile.write(target, "new version".toByteArray()) }
        assertArrayEquals("saved version".toByteArray(), target.readBytes())
        assertTrue(blocker.isDirectory)   // the failure did not clobber anything else
    }

    @Test fun aFirstSaveThatFailsCreatesNoFile() {
        val target = File(tmp.root, "new.json")
        File(tmp.root, "new.json.tmp").apply { mkdirs() }.let { File(it, "in-the-way").writeText("x") }
        assertThrows(IOException::class.java) { AtomicFile.write(target, "data".toByteArray()) }
        assertFalse(target.exists())
    }
}
