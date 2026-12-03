package com.example.pauseplay

import android.app.Application
import com.example.pauseplay.data.SleepTimerRepository
import com.example.pauseplay.ecobee.data.EcobeeBridgeRepository

class PausePlayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SleepTimerRepository.init(this)
        EcobeeBridgeRepository.init(this)
    }
}
