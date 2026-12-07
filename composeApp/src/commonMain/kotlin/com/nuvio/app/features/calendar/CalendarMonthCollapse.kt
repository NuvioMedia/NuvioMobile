package com.nuvio.app.features.calendar

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.nuvio.app.core.ui.NuvioTokens

@Stable
internal class MonthCollapse {
    var fraction by mutableFloatStateOf(0f)
        private set
    var range = 0f
    private var collapsing = false

    val isCollapsed: Boolean get() = fraction > 0.5f

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
            if (available.y < 0f) Offset(0f, move(available.y)) else Offset.Zero

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
            if (available.y > 0f) Offset(0f, move(available.y)) else Offset.Zero

        override suspend fun onPreFling(available: Velocity): Velocity =
            if (fraction > 0f && fraction < 1f) available else Velocity.Zero
    }

    private fun move(delta: Float): Float {
        if (range <= 0f) return 0f
        val next = (fraction - delta / range).coerceIn(0f, 1f)
        val consumed = (fraction - next) * range
        if (next != fraction) {
            collapsing = next > fraction
            fraction = next
        }
        return consumed
    }

    suspend fun settle() {
        if (fraction <= 0f || fraction >= 1f) return
        animate(
            initialValue = fraction,
            targetValue = if (collapsing) 1f else 0f,
            animationSpec = tween(NuvioTokens.Motion.normalMillis, easing = NuvioTokens.Motion.standard),
        ) { value, _ -> fraction = value }
    }

    fun reset() {
        fraction = 0f
    }
}
