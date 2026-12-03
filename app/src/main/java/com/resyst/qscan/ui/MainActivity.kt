package com.resyst.qscan.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.resyst.qscan.QScanApp
import com.resyst.qscan.ui.navigation.QScanNavHost
import com.resyst.qscan.ui.theme.QScanTheme
import com.resyst.qscan.update.UpdateDialogHost
import com.resyst.qscan.update.Updater

/**
 * Single-activity Compose entry point for QScan, observing persisted theme preference
 * and computing adaptive WindowSizeClass layout metrics.
 */
@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as QScanApp).container

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isTablet = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
            val isDark by container.repository
                .observeIsDarkTheme()
                .collectAsStateWithLifecycle(initialValue = true)

            LaunchedEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
            }

            QScanTheme(darkTheme = isDark) {
                QScanNavHost(
                    container = container,
                    isTablet = isTablet
                )
                UpdateDialogHost()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Updater.onResume()
    }

    override fun onPause() {
        Updater.onPause()
        super.onPause()
    }
}
