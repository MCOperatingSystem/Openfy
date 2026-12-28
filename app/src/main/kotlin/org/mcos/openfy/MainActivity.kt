// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import android.Manifest
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private var link: ListenableFuture<MediaController>? = null
    private val mayNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { OpenfyTheme { Openfy() } }
        // (for the buttons outside the app; the music plays without it too)
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33) mayNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onStart() {
        super.onStart()
        // this starts the service that keeps the music on once something plays
        link = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlayerService::class.java))).buildAsync()
    }

    override fun onStop() {
        link?.let(MediaController::releaseFuture)
        link = null
        super.onStop()
    }
}
