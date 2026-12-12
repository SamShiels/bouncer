package com.sam.bouncer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.sam.bouncer.BouncerApp
import com.sam.bouncer.ui.blocklist.BlocklistScreen
import com.sam.bouncer.ui.feeds.FeedsScreen
import com.sam.bouncer.ui.home.HomeScreen
import com.sam.bouncer.ui.log.BlockedLogScreen
import com.sam.bouncer.ui.onboarding.OnboardingScreen
import com.sam.bouncer.ui.settings.SettingsScreen
import com.sam.bouncer.ui.theme.BouncerTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            val app = application as BouncerApp
            BouncerTheme { Root(app) }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as BouncerApp).roles.refresh()
    }
}

@Composable
fun Root(app: BouncerApp) {
    val settings by app.settings.state.collectAsState()
    val loaded by app.settings.loaded.collectAsState()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        app.roles.refresh()
    }
    if (!loaded) return

    if (!settings.onboarded) {
        OnboardingScreen(app = app, roles = app.roles, requestRole = launcher, onFinished = { app.markOnboarded() })
    } else {
        AppNav(app, launcher)
    }
}

private data class NavItem(val route: String, val label: String, val icon: ImageVector)

// The book's sections: cover, directory, sources, ledger, colophon.
private val items = listOf(
    NavItem("home", "Cover", Icons.Filled.MenuBook),
    NavItem("blocklist", "Directory", Icons.Filled.Contacts),
    NavItem("feeds", "Sources", Icons.Filled.RssFeed),
    NavItem("log", "Ledger", Icons.Filled.ReceiptLong),
    NavItem("settings", "Colophon", Icons.Filled.Settings),
)

@Composable
fun AppNav(app: BouncerApp, launcher: ActivityResultLauncher<Intent>) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val current = backStack?.destination?.route

    // One bottom-bar navigation: collapse back to the cover, reusing saved
    // state, so each section's scroll position (and open dialogs) survives
    // the round trip.
    fun goTo(route: String) {
        navController.navigate(route) {
            popUpTo("home") { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                items.forEach { item ->
                    NavigationBarItem(
                        selected = current == item.route,
                        onClick = { goTo(item.route) },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = {
                            Text(
                                item.label,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding),
        ) {
            composable("home") { HomeScreen(app, launcher) }
            composable("blocklist") { BlocklistScreen(app) }
            composable("feeds") { FeedsScreen(app) }
            composable("log") { BlockedLogScreen(app) { pre -> app.pendingAdd.value = pre; goTo("blocklist") } }
            composable("settings") { SettingsScreen(app, launcher) }
        }
    }
}
