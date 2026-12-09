package com.nuvio.app.navigation

import androidx.compose.runtime.staticCompositionLocalOf

class LibraryToolbarItem {
    var isVisible: Boolean = false
        private set
    var isSaved: Boolean = false
        private set
    var label: String = ""
        private set
    private var onToggle: (() -> Unit)? = null
    private var listener: (() -> Unit)? = null

    fun observe(listener: () -> Unit) {
        this.listener = listener
        listener()
    }

    fun toggle() {
        onToggle?.invoke()
    }

    internal fun update(isVisible: Boolean, isSaved: Boolean, label: String, onToggle: () -> Unit) {
        this.onToggle = onToggle
        if (this.isVisible == isVisible && this.isSaved == isSaved && this.label == label) return
        this.isVisible = isVisible
        this.isSaved = isSaved
        this.label = label
        listener?.invoke()
    }

    internal fun hide() {
        if (!isVisible) return
        isVisible = false
        listener?.invoke()
    }
}

val LocalLibraryToolbarItem = staticCompositionLocalOf<LibraryToolbarItem?> { null }
