package io.ericlee.niconeko.ui.player

/** Android accepts PiP aspect ratios between 1:2.39 and 2.39:1. Use the actual video geometry. */
internal fun pictureInPictureRatio(width: Int, height: Int, pixelRatio: Float): Float {
    if (width <= 0 || height <= 0 || !pixelRatio.isFinite() || pixelRatio <= 0f) return 16f / 9f
    return (width.toDouble() * pixelRatio / height).coerceIn(1.0 / 2.39, 2.39).toFloat()
}

/** Round the lower bound inward so rational quantization cannot exceed Android's legal range. */
internal fun pictureInPictureNumerator(width: Int, height: Int, pixelRatio: Float): Int =
    (pictureInPictureRatio(width, height, pixelRatio) * 10_000).toInt().coerceIn(4185, 23900)
