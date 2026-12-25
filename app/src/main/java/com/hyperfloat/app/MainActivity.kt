package com.hyperfloat.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hyperfloat.app.model.HyperPrefsStore
import com.hyperfloat.app.root.PrivilegedBridge
import com.hyperfloat.app.ui.HyperControlCenterScreen
import com.hyperfloat.app.ui.theme.HyperFloatTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val prefsStore = HyperPrefsStore(applicationContext)
        PrivilegedBridge.init(applicationContext, prefsStore.current.backendMode)

        setContent {
            HyperFloatTheme {
                HyperControlCenterScreen(prefsStore = prefsStore)
            }
        }
    }
}
