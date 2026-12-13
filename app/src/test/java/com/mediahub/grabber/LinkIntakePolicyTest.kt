package com.mediahub.grabber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkIntakePolicyTest {
    @Test
    fun extracts_the_first_shared_http_link_and_ignores_text_without_one() {
        assertEquals(
            "https://example.com/watch?v=abc",
            LinkIntakePolicy.extractUrl("See this https://example.com/watch?v=abc and https://other.example/")
        )
        assertEquals(null, LinkIntakePolicy.extractUrl("No link here"))
    }

    @Test
    fun identifies_supported_collection_url_shapes_without_changing_other_links() {
        for (url in listOf(
            "https://example.com/watch?list=abc",
            "https://example.com/playlist/abc",
            "https://example.com/user/name/videos",
            "https://example.com/@name"
        )) {
            assertTrue(url, LinkIntakePolicy.looksLikeCollection(url))
        }
        assertFalse(LinkIntakePolicy.looksLikeCollection("https://example.com/watch?v=abc"))
    }
}
