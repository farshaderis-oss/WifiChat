package com.wifichat

import android.app.Application
import com.wifichat.data.repository.ChatRepository

class WIFIChatApp : Application() {
    lateinit var repository: ChatRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ChatRepository(this)
    }
}
