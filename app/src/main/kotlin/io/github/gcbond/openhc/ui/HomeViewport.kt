package io.github.gcbond.openhc.ui

/** Home sizes use the app viewport, excluding any space reserved by the car's own UI. Values are dp. */
internal data class HomeViewport(
    val width: Float,
    val height: Float,
    val fontScale: Float,
    val density: Density = when {
        height / fontScale.coerceAtLeast(1f) < 330f -> Density.TIGHT
        height / fontScale.coerceAtLeast(1f) < 510f || width < 560f -> Density.COMPACT
        else -> Density.REGULAR
    },
) {
    enum class Density { REGULAR, COMPACT, TIGHT }

    val compact get() = density != Density.REGULAR
    val tight get() = density == Density.TIGHT
    val side get() = if (tight || width < 480f) 10f else if (compact || width < 650f) 16f else 32f
    val cardPad get() = if (tight) 8f else if (compact) 10f else 24f
    val gap get() = if (tight) 6f else if (compact) 8f else 18f
    val cardWidth get() = (width - 2 * (side + cardPad)).coerceAtLeast(0f)
    val twoColumns get() = cardWidth >= 480f * fontScale.coerceAtLeast(1f)
    val parallelActions get() = cardWidth >= 320f * fontScale.coerceAtLeast(1f)
    val rowWidth get() = minOf(cardWidth, 2 * 380f + gap)
    val tileWidth get() = if (twoColumns) (rowWidth - gap) / 2 else rowWidth
    val tilePad get() = if (tight) 8f else if (compact) 12f else 16f
    val qrBesideInstructions get() = compact && twoColumns
    val qrColumnWidth get() = if (qrBesideInstructions) rowWidth * 0.40f else rowWidth

    // Preserve scan reliability; scroll in unusually small windows instead of making the QR tiny.
    val qrSize get() = minOf(
        qrColumnWidth,
        minOf(QrPinLayout.MAX_QR, (height * if (qrBesideInstructions) 0.54f else 0.42f).coerceAtLeast(QrPinLayout.MIN_QR)),
    ).coerceAtLeast(1f)

    fun denser(): HomeViewport? = when (density) {
        Density.REGULAR -> copy(density = Density.COMPACT)
        Density.COMPACT -> copy(density = Density.TIGHT)
        Density.TIGHT -> null
    }
}
