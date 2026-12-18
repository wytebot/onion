package com.dfox.onion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinksTest {
    @Test fun accepts_a_project_link() = assertEquals("3f2a9c1e-7b4d-4e8f-9a0b-1c2d3e4f5a6b", projectIdFromLink("onion", "project", "3f2a9c1e-7b4d-4e8f-9a0b-1c2d3e4f5a6b"))
    @Test fun rejects_other_schemes_and_hosts() {
        assertNull(projectIdFromLink("https", "project", "abcdefgh1234"))
        assertNull(projectIdFromLink("onion", "billing", "abcdefgh1234"))
    }
    @Test fun rejects_missing_or_malformed_ids() {
        assertNull(projectIdFromLink("onion", "project", null))
        assertNull(projectIdFromLink("onion", "project", "../../etc"))
        assertNull(projectIdFromLink("onion", "project", "short"))
    }
}
