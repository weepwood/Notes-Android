package com.weepwood.yuquecapture

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.work.Configuration

class CaptureApp : Application(), Configuration.Provider {
    override fun onCreate() {
        super.onCreate()
        GitLibraries.prepare(this)
        // Only user-facing startup needs to catch up. A worker-only process must not schedule itself.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                unregisterActivityLifecycleCallbacks(this)
                android.os.Handler(mainLooper).postDelayed({ recoverGit(this@CaptureApp) },1500)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()
}
