package com.weepwood.yuquecapture

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.os.Bundle
import android.view.WindowManager.LayoutParams.FLAG_SECURE

/** A confirmation belongs to one window. Never replay a pending choice after rotation. */
internal fun AlertDialog.Builder.showFor(host: Activity) = create().showFor(host)

internal fun AlertDialog.showFor(host: Activity, closed: () -> Unit = {}): Boolean {
    if (host.isFinishing || host.isDestroyed) return false
    // Registered on this Activity only (API 29+). A dialog is a separate window and
    // Android does not automatically dismiss it when replacing the hosting Activity.
    val observer = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityDestroyed(activity: Activity) = dismiss()
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    }
    if ((host.window.attributes.flags and FLAG_SECURE) != 0) window?.addFlags(FLAG_SECURE)
    setOnDismissListener {
        host.unregisterActivityLifecycleCallbacks(observer)
        closed()
    }
    host.registerActivityLifecycleCallbacks(observer)
    show()
    return true
}
