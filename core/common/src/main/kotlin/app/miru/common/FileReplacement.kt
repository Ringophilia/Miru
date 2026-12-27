// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Replace an app-private file only after its entire new contents have been written.
 * A failed write or rename must never truncate the previous usable copy. */
@Throws(IOException::class)
fun File.replaceAtomically(sync: Boolean = false, write: (FileOutputStream) -> Unit) {
    val directory = absoluteFile.parentFile ?: throw IOException("Missing parent directory")
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw IOException("Cannot create parent directory")
    }
    val temporary = File.createTempFile(".miru-", ".tmp", directory)
    try {
        FileOutputStream(temporary).use { output ->
            write(output)
            output.flush()
            if (sync) output.fd.sync()
        }
        Files.move(temporary.toPath(), toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (failure: Throwable) {
        try { Files.deleteIfExists(temporary.toPath()) } catch (cleanup: IOException) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
}
