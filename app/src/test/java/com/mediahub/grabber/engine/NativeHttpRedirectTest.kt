package com.mediahub.grabber.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeHttpRedirectTest {

    @Test
    fun allowsHttpsRedirectsWithinInstagramFamily() {
        assertTrue(NativeHttp.isSafePublicPageRedirect(
            "https://instagram.com/p/example/",
            "https://www.instagram.com/p/example/"
        ))
        assertTrue(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "https://m.instagram.com/p/example/"
        ))
    }

    @Test
    fun allowsKnownShortLinkRedirectWithinRedditFamily() {
        assertTrue(NativeHttp.isSafePublicPageRedirect(
            "https://redd.it/example",
            "https://www.reddit.com/comments/example/"
        ))
    }

    @Test
    fun rejectsCrossPlatformAndNonHttpsRedirects() {
        assertFalse(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "https://cdninstagram.example/image.jpg"
        ))
        assertFalse(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "http://www.instagram.com/p/example/"
        ))
        assertFalse(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "https://example.com/"
        ))
    }

    @Test
    fun rejectsCredentialsAndNonStandardPorts() {
        assertFalse(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "https://user:pass@www.instagram.com/p/example/"
        ))
        assertFalse(NativeHttp.isSafePublicPageRedirect(
            "https://www.instagram.com/p/example/",
            "https://www.instagram.com:8443/p/example/"
        ))
    }
}
