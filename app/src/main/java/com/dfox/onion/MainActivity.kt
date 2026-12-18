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

    override fun onResume() {
        super.onResume()
        vm.refreshPro()   // picks up a payment finished in the browser
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { OnionTheme { OnionApp(vm) } }
    }
}
