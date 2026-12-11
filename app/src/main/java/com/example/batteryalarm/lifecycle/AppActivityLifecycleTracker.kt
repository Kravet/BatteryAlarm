package com.example.batteryalarm.lifecycle

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether this process currently has any started Activities.
 *
 * This reports Activity lifecycle visibility, not Android process importance. A foreground service
 * can raise process importance without making an Activity visible.
 */
object AppActivityLifecycleTracker : Application.ActivityLifecycleCallbacks {
    private val startedActivities = AtomicInteger(0)

    @Volatile
    private var registered = false

    @Synchronized
    fun register(application: Application) {
        if (registered) return
        application.registerActivityLifecycleCallbacks(this)
        registered = true
    }

    fun currentVisibility(): String = when {
        !registered -> VISIBILITY_UNKNOWN
        startedActivities.get() > 0 -> VISIBILITY_VISIBLE
        else -> VISIBILITY_BACKGROUND
    }

    override fun onActivityStarted(activity: Activity) {
        startedActivities.incrementAndGet()
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities.updateAndGet { count -> (count - 1).coerceAtLeast(0) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    const val VISIBILITY_UNKNOWN = "unknown"
    const val VISIBILITY_VISIBLE = "visible"
    const val VISIBILITY_BACKGROUND = "background"
}
