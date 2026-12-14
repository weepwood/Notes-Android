package com.weepwood.yuquecapture

import android.app.Application
import androidx.work.Configuration

class CaptureApp : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()
}
