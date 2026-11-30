package com.example.chatgpt_mealplanner.core.web

import okhttp3.HttpUrl

/** What can be told from a Reddit link without reading Reddit. */
object RedditLink {
    fun isReddit(host: String): Boolean {
        val h = host.lowercase()
        return h == "redd.it" || h.endsWith(".redd.it") || h == "reddit.com" || h.endsWith(".reddit.com")
    }

    /** The post's title as its address spells it ("/comments/abc/crispy_chilli_beef/"), or null for a short link. */
    fun titleFrom(url: HttpUrl): String? {
        val parts = url.pathSegments
        val at = parts.indexOf("comments")
        val slug = if (at >= 0) parts.getOrNull(at + 2) else null
        return slug?.split('_', '-')?.filter { it.isNotBlank() }?.joinToString(" ")?.takeIf { it.isNotBlank() }
    }

    fun describe(url: HttpUrl): String {
        val title = titleFrom(url)
        return "REDDIT LINK: the app can't read Reddit posts, so don't say the link is broken or that you only saw \"reddit\". " +
            if (title != null) {
                "The address gives the post's title, which may be shortened: \"$title\". If that shows what the dish is, follow the " +
                    "RECIPE IDEAS rule using it; otherwise ask for a screenshot of the post or the name of the dish."
            } else {
                "This link doesn't include the post's title. Ask for a screenshot of the post or the name of the dish."
            }
    }
}
