// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

internal val DownloadItem.active: Boolean
    get() = status == "running" || status == "queued" || status == "waiting_network"

/** The list keeps live progress. Android only needs periodic progress notifications. */
internal class DownloadNotificationUpdates(private val serviceStartedAt: Long) {
    enum class Action { SHOW, CANCEL, NONE }

    private data class Sent(val status: String, val name: String, val error: String?, val atMs: Long)
    private val sent = mutableMapOf<String, Sent>()

    fun next(item: DownloadItem, elapsedMs: Long): Action {
        val previous = sent[item.id]
        // Do not announce every completed download on every service restart.
        if (item.status == "completed" && (item.completedAt ?: 0) < serviceStartedAt && previous == null) {
            return Action.NONE
        }
        if (previous != null && previous.status == item.status &&
            previous.name == item.fileName && previous.error == item.error
        ) {
            if (item.status != "running" || elapsedMs - previous.atMs < 1_000) return Action.NONE
        }
        sent[item.id] = Sent(item.status, item.fileName, item.error, elapsedMs)
        return when (item.status) {
            "running", "queued", "waiting_network", "paused", "failed", "completed" -> Action.SHOW
            else -> Action.CANCEL
        }
    }
}
