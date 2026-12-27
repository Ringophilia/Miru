// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.common

/** Power-of-two Android decoder sample. Bound the long edge, including for panoramas. */
fun previewSampleSize(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    val longest = maxOf(width, height)
    var sample = 1
    while (longest / sample / 2 >= targetPx) sample *= 2
    return sample
}
