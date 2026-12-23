package com.rxdev.clairvoyance

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat

class ClairvoyanceMainActivity : ComponentActivity() {
    private val app by lazy { application as ClairvoyanceApp }
    private var openObeliskEvent by mutableIntStateOf(0)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        app.repository.setForegroundActive(true)
    }

    private val googleConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        app.repository.handleGoogleAuthResult(this, result.data, result.resultCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = AndroidColor.parseColor("#0C0910")
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permLauncher.launch(perms.toTypedArray())

        val arrivalQuestId = intent?.getStringExtra(ArrivalCheckWorker.EXTRA_COMPLETE_PROMPT_QUEST_ID)
        if (intent?.getBooleanExtra(AutoObeliskWorker.EXTRA_OPEN_OBELISK_SUGGESTIONS, false) == true) {
            openObeliskEvent = 1
        }

        setContent {
            ClairvoyanceTheme {
                val state by app.repository.uiState.collectAsState()
                ClairvoyanceMainScreen(
                    state = state,
                    arrivalPromptQuestId = arrivalQuestId,
                    openObeliskEvent = openObeliskEvent,
                    repo = app.repository,
                    onRequestPermission = { p -> permLauncher.launch(arrayOf(p)) },
                    onStartGoogleSignIn = { includeTasks, includeGmail ->
                        app.repository.startGoogleSignIn(
                            launchConsent = { pi ->
                                googleConsentLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                            },
                            includeTasks = includeTasks,
                            includeGmail = includeGmail,
                        )
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(AutoObeliskWorker.EXTRA_OPEN_OBELISK_SUGGESTIONS, false)) {
            openObeliskEvent++
        }
    }

    override fun onStart() {
        super.onStart()
        app.repository.setForegroundActive(true)
    }

    override fun onStop() {
        app.repository.setForegroundActive(false)
        super.onStop()
    }
}
