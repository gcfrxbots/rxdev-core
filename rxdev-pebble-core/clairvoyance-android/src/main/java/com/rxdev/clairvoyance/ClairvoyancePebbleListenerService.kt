package com.rxdev.clairvoyance

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Lightweight PebbleKit2 listener service placeholder; primary live routing uses
 * PebbleKit2's DefaultPebbleListenerService registration when available.
 */
class ClairvoyancePebbleListenerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
