package com.dfox.onion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.dfox.onion.ui.OnionApp
import com.dfox.onion.ui.theme.OnionTheme

class MainActivity : ComponentActivity() {
    private val vm: OnionViewModel by viewModels()

    private fun handleLink(i: android.content.Intent?) {
        val uri = i?.data ?: return
        projectIdFromLink(uri.scheme, uri.host, uri.pathSegments.firstOrNull())?.let { vm.openFromLink(it) }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshPro()   // reconcile pending checkout with the server when returning from the browser
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.data?.scheme == "onion" && intent.data?.host == "billing") vm.refreshPro()
        handleLink(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { OnionTheme { OnionApp(vm) } }
        handleLink(intent)
    }
}
