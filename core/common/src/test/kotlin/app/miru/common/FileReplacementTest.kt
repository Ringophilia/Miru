// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileReplacementTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun interruptedWritePreservesTheReadableCopyAndRemovesTheScratchFile() {
        val target = folder.root.resolve("session/state.json")
        target.replaceAtomically { it.write("previous".toByteArray()) }
        assertThrows(IOException::class.java) {
            target.replaceAtomically {
                it.write("partial".toByteArray())
                throw IOException("out of space")
            }
        }
        assertEquals("previous", target.readText())
        assertEquals(listOf(target), target.parentFile.listFiles()!!.toList())
        target.replaceAtomically(sync = true) { it.write("next".toByteArray()) }
        assertEquals("next", target.readText())
    }

    @Test fun cancellingAPartialTransferPreservesTheInitialFailure() {
        val original = IOException("read failed")
        val closing = IOException("close failed")
        java.io.Closeable { throw closing }.closeOnDiscard(original)
        assertSame(closing, original.suppressed.single())
    }
}
