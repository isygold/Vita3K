package org.vita3k.emulator.overlay

data class OverlayLayout(
    val positions: Map<Int, OverlayPosition> = emptyMap()
) {
    fun positionFor(buttonType: Int): OverlayPosition? = positions[buttonType]

    fun scaleFor(buttonType: Int): Float =
        OverlayStore.normalizeControlScale(positionFor(buttonType)?.scale ?: 1f)

    fun withPosition(buttonType: Int, normalizedX: Float, normalizedY: Float): OverlayLayout =
        copy(
            positions = positions + (
                buttonType to OverlayPosition(
                    normalizedX = normalizedX.coerceNormalizedCoordinate(),
                    normalizedY = normalizedY.coerceNormalizedCoordinate(),
                    scale = scaleFor(buttonType)
                )
            )
        )

    fun withScale(buttonType: Int, scale: Float): OverlayLayout {
        val position = positionFor(buttonType) ?: return this
        return copy(
            positions = positions + (
                buttonType to position.copy(
                    scale = OverlayStore.normalizeControlScale(scale)
                )
            )
        )
    }

    fun normalized(): OverlayLayout =
        copy(
            positions = positions.mapValues { (_, position) ->
                OverlayPosition(
                    normalizedX = position.normalizedX.coerceNormalizedCoordinate(),
                    normalizedY = position.normalizedY.coerceNormalizedCoordinate(),
                    scale = OverlayStore.normalizeControlScale(position.scale)
                )
            }
        )
}

data class OverlayState(
    val config: OverlayConfig,
    val layout: OverlayLayout
)

internal fun Float.coerceNormalizedCoordinate(): Float {
    if (!isFinite()) {
        return 0f
    }
    return coerceIn(0f, 1f)
}
