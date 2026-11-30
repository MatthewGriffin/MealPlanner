package com.example.chatgpt_mealplanner.core.web

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedditLinkTest {
    @Test fun redditAddressesAreRecognised() {
        listOf("reddit.com", "www.reddit.com", "old.reddit.com", "redd.it", "i.redd.it").forEach { assertTrue(it, RedditLink.isReddit(it)) }
        assertTrue(!RedditLink.isReddit("notreddit.com"))
    }

    @Test fun thePostTitleComesFromTheAddress() {
        val url = "https://www.reddit.com/r/recipes/comments/1abc23/crispy_chilli_beef_noodles/?share_id=x".toHttpUrl()
        assertEquals("crispy chilli beef noodles", RedditLink.titleFrom(url))
        assertTrue(RedditLink.describe(url).contains("crispy chilli beef noodles"))
    }

    @Test fun aShortLinkHasNoTitleSoTheUserIsAsked() {
        val url = "https://www.reddit.com/r/recipes/s/AbCdEf123".toHttpUrl()
        assertNull(RedditLink.titleFrom(url))
        assertTrue(RedditLink.describe(url).contains("Ask for a screenshot"))
    }
}
