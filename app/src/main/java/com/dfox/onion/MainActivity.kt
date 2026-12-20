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
        val intent = i ?: return
        val uri = intent.data ?: return
        // A .onion archive opened from Files, email or a chat app: import it as a new project, then open it.
        if (intent.action == android.content.Intent.ACTION_VIEW && (uri.scheme == "content" || uri.scheme == "file")) {
            if (isOnionArchive(uri)) vm.importDfox(uri) { id -> if (id != null) vm.openFromLink(id) }
            else vm.notify("Only .onion project archives can be opened here")
            return
        }
        projectIdFromLink(uri.scheme, uri.host, uri.pathSegments.firstOrNull())?.let { vm.openFromLink(it) }
    }

    /** Checks the file's name, since other apps don't always give a useful MIME type. */
    private fun isOnionArchive(uri: android.net.Uri): Boolean {
        val name = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
        return name?.endsWith(".onion", ignoreCase = true) == true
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
