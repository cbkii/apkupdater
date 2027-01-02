package com.apkupdater.tracked

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable

@Composable internal fun NavigateUp(enabled:Boolean=true, action:()->Unit) {
    IconButton(enabled=enabled,onClick=action) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
}

@Composable internal fun CancelWork(description:String, action:()->Unit) {
    IconButton(onClick=action) { Icon(Icons.Default.Stop, description) }
}
