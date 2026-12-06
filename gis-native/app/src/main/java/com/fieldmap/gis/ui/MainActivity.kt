package com.fieldmap.gis.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AppTheme { Root() } }
    }
}

private val Scheme = lightColorScheme(
    primary = Color(0xFF0B3B46), onPrimary = Color.White,
    secondary = Color(0xFF14B8A6), tertiary = Color(0xFFF97316),
    primaryContainer = Color(0xFFD5F2EE), onPrimaryContainer = Color(0xFF0B3B46),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    // الواجهة عربية من اليمين إلى اليسار
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(colorScheme = Scheme) { Surface(Modifier.fillMaxSize()) { content() } }
    }
}

@Composable
fun Root(vm: AppViewModel = viewModel()) {
    Box(Modifier.fillMaxSize()) {
        if (vm.current == null) ProjectsScreen(vm) else MapScreen(vm)
        Overlays(vm)
    }
}
