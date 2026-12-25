package com.hyperfloat.app.xposed

import androidx.annotation.Keep

@Keep
object HyperXposedStatus {
    /**
     * Returns false normally; hooked by HyperFreeformHook in LSPosed to return true when active.
     */
    @Keep
    @JvmStatic
    fun isModuleActive(): Boolean = false
}
