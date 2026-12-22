package com.rxdev.clairvoyance

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

class ClairvoyanceMainActivity : ComponentActivity() {
    private val app by lazy { application as ClairvoyanceApp }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        app.repository.setForegroundActive(true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permLauncher.launch(perms.toTypedArray())

        val arrivalQuestId = intent?.getStringExtra(ArrivalCheckWorker.EXTRA_COMPLETE_PROMPT_QUEST_ID)

        setContent {
            ClairvoyanceTheme {
                val state by app.repository.uiState.collectAsState()
                ClairvoyanceMainScreen(
                    state = state,
                    arrivalPromptQuestId = arrivalQuestId,
                    repo = app.repository,
                    onRequestPermission = { p -> permLauncher.launch(arrayOf(p)) },
                )
            }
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
