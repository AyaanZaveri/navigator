/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop), by way of
 * kushagrasinghx/BitChord (GPL-3.0), which carries the changes listed below.
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 * Navigator: asFrameworkPaint() became the nativePaint extension (Compose 1.13).
 */
package app.navigator.ui.components.backdrop.internal

import android.graphics.BlurMaskFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.nativePaint
import app.navigator.ui.components.backdrop.RuntimeShader
import app.navigator.ui.components.backdrop.asAndroidRuntimeShader

internal fun Paint.blur(radius: Float) {
    this.nativePaint.maskFilter =
        if (radius > 0f) BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
        else null
}

internal fun Paint.setRuntimeShader(runtimeShader: RuntimeShader?) {
    this.nativePaint.shader = runtimeShader?.asAndroidRuntimeShader()
}
