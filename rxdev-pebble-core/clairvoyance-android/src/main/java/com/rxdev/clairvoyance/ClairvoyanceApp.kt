package com.rxdev.clairvoyance

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ClairvoyanceApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    lateinit var store: ClairvoyanceStore
        private set
    lateinit var repository: ClairvoyanceRepository
        private set
    lateinit var pebbleBridge: ClairvoyancePebbleBridge
        private set

    override fun onCreate() {
        super.onCreate()
        store = ClairvoyanceStore(this)
        repository = ClairvoyanceRepository(this, store, scope)
        pebbleBridge = ClairvoyancePebbleBridge(this, repository, scope)
        repository.attachPebbleBridge(pebbleBridge)
    }
}
