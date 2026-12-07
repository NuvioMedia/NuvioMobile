package com.nuvio.app

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp

class VerticalBar {
    internal var padding by mutableStateOf(PaddingValues())
        private set
    internal var width by mutableStateOf(0.dp)
        private set

    fun update(start: Double, end: Double, safeStart: Double, safeEnd: Double) {
        padding = PaddingValues(start = maxOf(start, safeStart).dp, end = maxOf(end, safeEnd).dp)
        width = (start + end).dp
    }
}
