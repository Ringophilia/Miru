// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

import java.io.Closeable

/**
 * Release an abandoned stream or lease. A failed close must not interrupt cleanup of the
 * remaining resources or replace the original exception. Never use this for a successful write.
 */
fun Closeable?.closeOnDiscard(cause: Throwable? = null) {
    if (this == null) return
    try {
        close()
    } catch (failure: Exception) {
        if (failure !== cause) cause?.addSuppressed(failure)
    }
}
