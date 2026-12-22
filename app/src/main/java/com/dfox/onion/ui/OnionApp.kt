package com.dfox.onion.ui

import androidx.navigation.NavBackStackEntry
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import com.dfox.onion.ui.studio.StudioToast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dfox.onion.OnionViewModel
import com.dfox.onion.ui.components.ActionSheet
import com.dfox.onion.ui.components.ProcessingDialog
import com.dfox.onion.ui.components.SheetAction
import com.dfox.onion.ui.screens.*
import com.dfox.onion.ui.theme.OnionColors as C
import androidx.compose.ui.unit.dp

object Routes {
    const val Library = "library"
    const val Studio = "studio/{id}"
    const val Fx = "fx/{id}"
    const val Saved = "saved/{id}"
    const val Review = "review/{id}"
    const val Result = "result/{jobId}"
    const val Pro = "pro"
    const val Settings = "settings"
    const val Help = "help"
    const val Beats = "beats"
    const val Legal = "legal"
    fun studio(id: String) = "studio/$id"
    fun fx(id: String) = "fx/$id"
    fun saved(id: String) = "saved/$id"
    fun review(id: String) = "review/$id"
    fun result(jobId: String) = "result/$jobId"
}


/** A route argument, or "" if the entry has none. Screens already treat an unknown id as "not found" and go back. */
private fun NavBackStackEntry.argId(key: String = "id"): String = arguments?.getString(key).orEmpty()

@Composable
fun OnionApp(vm: OnionViewModel) {
    val nav = rememberNavController()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(ui.message) {
        ui.message?.let { snack.showSnackbar(it); vm.notify(null) }
    }

    fun go(route: String) { nav.navigate(route) { launchSingleTop = true } }

    // Back that can't over-pop. A double tap, or a screen that calls back itself ("project not found") while it is
    // already animating out, used to pop the library too. That left an empty back stack: a plain dark screen.
    // Only the screen currently on top may go back, and never past the first screen.
    fun back(from: NavBackStackEntry) {
        if (nav.currentBackStackEntry?.id == from.id && nav.previousBackStackEntry != null) nav.popBackStack()
    }

    // Remember which project is open in the studio so it can be offered back if Android kills the app (see OnionViewModel.markStudio).
    val backEntry by nav.currentBackStackEntryAsState()
    LaunchedEffect(backEntry) {
        val e = backEntry ?: return@LaunchedEffect
        when (e.destination.route) {
            Routes.Studio, Routes.Fx, Routes.Saved, Routes.Review -> vm.markStudio(e.arguments?.getString("id"))
            Routes.Library -> vm.markStudio(null)
        }
    }
    val resumeId by vm.resumeOffer.collectAsStateWithLifecycle()

    val finishedExport by vm.exportResult.collectAsStateWithLifecycle()
    LaunchedEffect(finishedExport) {
        val job = finishedExport ?: return@LaunchedEffect
        vm.consumeExportResult()
        go(Routes.result(job))
    }

    val savedToFinished by vm.showFinished.collectAsStateWithLifecycle()
    LaunchedEffect(savedToFinished) { if (savedToFinished) nav.popBackStack(Routes.Library, false) }   // the library consumes the flag and opens Finished

    val link by vm.deepLink.collectAsStateWithLifecycle()
    LaunchedEffect(link, ui.loaded) {
        val id = link ?: return@LaunchedEffect
        if (!ui.loaded) return@LaunchedEffect
        vm.consumeDeepLink()
        if (ui.projects.any { it.id == id }) { vm.openProject(id); go(Routes.review(id)) }
        else vm.notify("That project isn't on this device.")
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        containerColor = C.Bg,
        contentWindowInsets = WindowInsets.navigationBars,      // nothing sits under the system buttons
    ) { pad ->
        NavHost(nav, startDestination = Routes.Library, modifier = Modifier.padding(pad).fillMaxSize()) {
            composable(Routes.Library) {
                LibraryScreen(vm, onOpen = { vm.openProject(it); go(Routes.studio(it)) }, onMenu = { menu = true },
                    onSettingsOf = { go(Routes.saved(it)) })
            }
            composable(Routes.Studio, listOf(navArgument("id") { type = NavType.StringType })) { e ->
                val id = e.argId()
                StudioScreen(vm, id, onBack = { back(e) }, onFx = { go(Routes.fx(id)) }, onReview = { go(Routes.review(id)) },
                    onSaved = { go(Routes.saved(id)) })
            }
            composable(Routes.Fx, listOf(navArgument("id") { type = NavType.StringType })) { e ->
                FxScreen(vm, e.argId(), onBack = { back(e) })
            }
            composable(Routes.Saved, listOf(navArgument("id") { type = NavType.StringType })) { e ->
                val id = e.argId()
                SavedSettingsScreen(vm, id, onBack = { back(e) }, onOpenStudio = { go(Routes.studio(id)) })
            }
            composable(Routes.Review, listOf(navArgument("id") { type = NavType.StringType })) { e ->
                ReviewScreen(vm, e.argId(), onBack = { back(e) }, onPro = { go(Routes.Pro) },
                    onListen = { go(Routes.result(it)) })
            }
            composable(Routes.Result, listOf(navArgument("jobId") { type = NavType.StringType })) { e ->
                ExportResultScreen(vm, e.argId("jobId"), onBack = { back(e) },
                    onDone = { if (nav.currentBackStackEntry?.id == e.id) nav.popBackStack(Routes.Library, false) })
            }
            composable(Routes.Pro) { e -> ProScreen(vm, onBack = { back(e) }) }
            composable(Routes.Settings) { e -> SettingsScreen(vm, onBack = { back(e) }, onPro = { go(Routes.Pro) }, onHelp = { go(Routes.Help) }, onLegal = { go(Routes.Legal) }) }
            composable(Routes.Help) { e -> HelpScreen(onBack = { back(e) }) }
            composable(Routes.Beats) { e -> BeatsScreen(vm, onBack = { back(e) }) }
            composable(Routes.Legal) { e -> LegalScreen(onBack = { back(e) }) }
        }
    }

    // Messages appear as the web build's toast: a dark pill at the top, under the status bar.
    SnackbarHost(snack, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 60.dp)) { data -> StudioToast(data.visuals.message) }
    }

    resumeId?.let { pid ->
        val name = ui.projects.firstOrNull { it.id == pid }?.name ?: "your project"
        AlertDialog(
            onDismissRequest = {}, containerColor = C.Surface2,
            title = { Text("Continue with your project?", color = C.Text) },
            text = { Text("Android closed Onion while you were working on “$name”. Yes opens it in the studio. No discards the project.", color = C.Text2) },
            confirmButton = { TextButton({ vm.acceptResume()?.let { go(Routes.studio(it)) } }) { Text("Yes", color = C.Accent) } },
            dismissButton = { TextButton({ vm.declineResume() }) { Text("No", color = C.Danger) } },
        )
    }

    ui.signInError?.let { err ->
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        AlertDialog(
            onDismissRequest = { vm.clearSignInError() }, containerColor = C.Surface2,
            title = { Text("Sign-in didn't finish", color = C.Text) },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(err, color = C.Text2) } },
            confirmButton = { TextButton({ clipboard.setText(androidx.compose.ui.text.AnnotatedString(err)) }) { Text("Copy", color = C.Accent) } },
            dismissButton = { TextButton({ vm.clearSignInError() }) { Text("Close", color = C.Text2) } },
        )
    }

    ui.processing?.let { ProcessingDialog(it, ui.processingDetail, if (ui.processingBackgroundable) ({ vm.dismissProcessing() }) else null) }

    // Sign in when signed out, sign out when signed in. Same account calls as Settings.
    val act = LocalContext.current as? android.app.Activity
    val account = if (ui.userEmail == null) {
        SheetAction("Sign in", Icons.Default.Login) {
            if (act == null) vm.notify("Sign-in needs the app open") else vm.signIn(act)
        }
    } else {
        SheetAction("Sign out", Icons.Default.Logout, subtitle = ui.userEmail) { vm.signOut(act) }
    }
    if (menu) ActionSheet(
        "Onion",
        listOf(
            account,
            SheetAction("Projects", Icons.Default.LibraryMusic) { nav.popBackStack(Routes.Library, false) },
            SheetAction("Beat library", Icons.Default.MusicNote) { go(Routes.Beats) },
            SheetAction("Onion Pro", Icons.Default.WorkspacePremium) { go(Routes.Pro) },
            SheetAction("Settings", Icons.Default.Settings) { go(Routes.Settings) },
            SheetAction("Help & tutorials", Icons.AutoMirrored.Filled.HelpOutline) { go(Routes.Help) },
            SheetAction("Legal", Icons.Default.Shield) { go(Routes.Legal) },
        ),
        onDismiss = { menu = false },
    )
}
