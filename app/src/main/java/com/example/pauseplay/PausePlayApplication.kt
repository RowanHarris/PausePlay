package com.example.pauseplay

import android.app.Application
import com.example.pauseplay.data.SleepTimerRepository

class PausePlayApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SleepTimerRepository.init(this)
    }
}
