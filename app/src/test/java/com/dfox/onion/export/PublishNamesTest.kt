package com.dfox.onion.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublishNamesTest {
    @Test fun mixesGoToMusicAndStemsToDownloads() {
        assertEquals("Music/Onion/", PublishNames.relativePath(stems = false))
        assertEquals("Download/Onion/", PublishNames.relativePath(stems = true))
        assertEquals("Music/Onion", PublishNames.placeLabel(false))
        assertEquals("Downloads/Onion", PublishNames.placeLabel(true))
    }

    @Test fun relativePathsEndWithASlashAsMediaStoreExpects() {
        assertTrue(PublishNames.relativePath(false).endsWith("/"))
        assertTrue(PublishNames.relativePath(true).endsWith("/"))
    }

    @Test fun displayNameKeepsTheFormatAndStemsAreZips() {
        assertEquals("My Song.wav", PublishNames.displayName("My Song", "wav", false))
        assertEquals("My Song.mp3", PublishNames.displayName("My Song", "mp3", false))
        assertEquals("My Song.m4a", PublishNames.displayName("My Song", "m4a", false))
        assertEquals("My Song-stems.zip", PublishNames.displayName("My Song", "wav", true))
    }

    @Test fun unknownFormatFallsBackToM4aLikeTheExporter() {
        assertEquals("Song.m4a", PublishNames.displayName("Song", "aac", false))
    }

    @Test fun unsafeCharactersAreReplacedAndPathTricksCannotEscapeTheFolder() {
        val n = PublishNames.displayName("../../etc/pass:wd*?", "wav", false)
        assertFalse(n.contains("/")); assertFalse(n.contains(":")); assertFalse(n.contains("*")); assertFalse(n.contains("?"))
        assertTrue(n.endsWith(".wav"))
    }

    @Test fun blankAndDotOnlyNamesGetTheDefaultTitle() {
        assertEquals("Onion mix.wav", PublishNames.displayName("", "wav", false))
        assertEquals("Onion mix.wav", PublishNames.displayName("   ", "wav", false))
        assertEquals("Onion mix.wav", PublishNames.displayName("...", "wav", false))
    }

    @Test fun titleIsCappedAtSixtyCharacters() {
        assertEquals(60, PublishNames.cleanTitle("a".repeat(200)).length)
    }

    @Test fun statusLineSaysWhereTheFileWentOrThatSavingFailed() {
        fun job(published: Boolean, uri: String?) = ExportJob(id = "j", projectId = "p", projectName = "Song", format = "wav", stems = false,
            state = JobState.Ready, createdAt = 0L, file = "/x/j.wav", publish = published, savedUri = uri)
        assertTrue(job(true, "content://media/1").statusLine().startsWith("Saved to Music/Onion"))
        assertTrue(job(true, null).statusLine().contains("couldn't be saved"))
        assertTrue(job(false, null).statusLine().startsWith("Last export ready"))
    }
}
