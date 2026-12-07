// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchQueryExtractorTest {
    @Test
    fun extractsQueriesForBuiltInAndMobileSearchEngines() {
        assertEquals(
            "kotlin coroutines",
            SearchQueryExtractor.extractSearchQuery("https://www.google.com/search?q=kotlin+coroutines&hl=en"),
        )
        assertEquals(
            "anime4k glsl",
            SearchQueryExtractor.extractSearchQuery("https://cn.bing.com/search?q=anime4k%20glsl"),
        )
        assertEquals(
            "rust adblock",
            SearchQueryExtractor.extractSearchQuery("https://duckduckgo.com/?q=rust+adblock&t=h_"),
        )
        assertEquals(
            "明日天气",
            SearchQueryExtractor.extractSearchQuery("https://www.baidu.com/s?wd=%E6%98%8E%E6%97%A5%E5%A4%A9%E6%B0%94"),
        )
        assertEquals(
            "哔哩哔哩",
            SearchQueryExtractor.extractSearchQuery("https://m.baidu.com/s?word=%E5%93%94%E5%93%A9%E5%93%94%E5%93%A9&from=844b"),
        )
        assertNull(SearchQueryExtractor.extractSearchQuery("https://mail.google.com/mail/u/0/?q=inbox"))
        assertNull(SearchQueryExtractor.extractSearchQuery("https://github.com/search?q=miru"))
    }

    @Test
    fun extractsQueryForCustomSearchTemplate() {
        val template = "https://search.example.org/find?lang=zh&term=%s"
        assertEquals(
            "miru browser",
            SearchQueryExtractor.extractSearchQuery("https://search.example.org/find?lang=zh&term=miru+browser", template),
        )
        assertNull(
            SearchQueryExtractor.extractSearchQuery("https://other.example.org/find?term=miru", template),
        )
    }

    @Test
    fun displayAddressRetainsSearchQueryAndCleansNormalHosts() {
        assertEquals(
            "kotlin multiplatform",
            SearchQueryExtractor.displayAddress("https://www.google.com/search?q=kotlin+multiplatform"),
        )
        assertEquals(
            "example.com",
            SearchQueryExtractor.displayAddress("https://www.example.com/docs/intro"),
        )
        assertEquals(
            "127.0.0.1:8080",
            SearchQueryExtractor.displayAddress("http://127.0.0.1:8080/page"),
        )
        assertEquals(
            "example.com",
            SearchQueryExtractor.displayAddress("https://www.example.com:443/"),
        )
    }

    @Test
    fun clipboardUrlExtractorRejectsCredentialsMultilineAndNonHttpText() {
        assertEquals(
            "https://github.com/Ringophilia/Miru",
            SearchQueryExtractor.extractClipboardUrl("  https://github.com/Ringophilia/Miru  "),
        )
        assertNull(SearchQueryExtractor.extractClipboardUrl("hello world"))
        assertNull(SearchQueryExtractor.extractClipboardUrl("javascript:alert(1)"))
        assertNull(SearchQueryExtractor.extractClipboardUrl("https://user:pass@example.com/secret"))
        assertNull(SearchQueryExtractor.extractClipboardUrl("https://a.com\nhttps://b.com"))
    }
}
