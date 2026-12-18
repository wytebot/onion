package com.dfox.onion.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class Mp3MimeTest {
    @Test fun mixMimeMapsEachExportFormat() {
        assertEquals("audio/wav", mixMime("wav"))
        assertEquals("audio/mpeg", mixMime("mp3"))
        assertEquals("audio/mp4", mixMime("m4a"))
    }
}
