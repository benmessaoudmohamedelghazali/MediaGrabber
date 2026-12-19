package com.mediahub.grabber.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenGraphMetadataTest {

    @Test
    fun parsesPropertyBeforeContent() {
        val html = """<meta property="og:image" content="https://cdn.example/image.jpg">"""
        assertEquals("https://cdn.example/image.jpg", OpenGraphMetadata.content(html, "og:image"))
    }

    @Test
    fun parsesContentBeforeProperty() {
        val html = """<meta content='https://cdn.example/image.jpg?x=1&amp;y=2' property='og:image'>"""
        assertEquals("https://cdn.example/image.jpg?x=1&y=2", OpenGraphMetadata.content(html, "og:image"))
    }

    @Test
    fun supportsNameAttributeForDescription() {
        val html = """<meta content="A page description" name="description">"""
        assertEquals("A page description", OpenGraphMetadata.content(html, "description"))
    }

    @Test
    fun ignoresOtherPropertiesAndUnboundedHtml() {
        assertNull(OpenGraphMetadata.content("""<meta property="og:title" content="Title">""", "og:image"))
        assertNull(OpenGraphMetadata.content("x".repeat(512 * 1024 + 1), "og:image"))
        assertNull(OpenGraphMetadata.content("", "og:image"))
    }
}
