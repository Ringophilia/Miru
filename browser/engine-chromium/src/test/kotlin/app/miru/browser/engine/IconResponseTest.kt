// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.browser.engine

import okhttp3.ResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IconResponseTest {
    private val limit = 1024 * 1024

    @Test fun rejectsOversizedLengthBeforeReading() {
        val body = object : ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = limit + 1L
            override fun source(): Buffer = error("Must not read the body")
        }
        assertNull(body.readIconBytes())
    }

    @Test fun boundsChunkedResponsesEvenWithoutContentLength() {
        fun body(size: Int) = object : ResponseBody() {
            private val data = Buffer().write(ByteArray(size))
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source() = data
        }
        assertEquals(limit, body(limit).readIconBytes()?.size)
        assertNull(body(limit + 1).readIconBytes())
    }
}
