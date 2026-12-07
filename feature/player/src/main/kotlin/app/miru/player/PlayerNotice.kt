// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.player

import androidx.annotation.StringRes

/**
 * Structured transient player notices rendered via [PlayerGlassToast].
 */
enum class PlayerNotice(@StringRes val messageRes: Int) {
    SKIPPED_INTRO(R.string.player_skipped_intro),
    SKIPPED_OUTRO(R.string.player_skipped_outro),
    DECODER_SWITCHED_AUTO(R.string.player_decoder_switched_auto),
    DECODER_SWITCHED_HARDWARE(R.string.player_decoder_switched_hardware),
    DECODER_SWITCHED_SOFTWARE(R.string.player_decoder_switched_software),
    DECODER_FALLBACK_SOFTWARE(R.string.player_decoder_fallback_software),
    SPEED_UNSUPPORTED(R.string.player_speed_unsupported),
}
