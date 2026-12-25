package com.constructioncost.nativeapp.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotSame
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class UpdateRetryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun failedCheckRetainsRetryAfterRecreationAndChecksAgain() {
        val restoration = StateRestorationTester(compose)
        var attempts = 0
        restoration.setContent {
            MaterialTheme {
                Column { AppUpdates(manual = true, checkLatest = { attempts++; throw IOException("deterministic offline fixture") }) }
            }
        }
        compose.onNodeWithText("Check for updates").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Retry").assertExists()
        compose.runOnIdle { assertEquals(2, attempts) }
    }
    /** Android 9 and 10 leave the certificates of an APK file out unless the older flag is set too, and every update then looked wrongly signed. */
    @Test fun anApkFileIsReadWithTheSignerOfTheInstalledApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installed = context.packageManager.getPackageInfo(context.packageName, packageFlags())
        val file = context.packageManager.getPackageArchiveInfo(context.packageCodePath, packageFlags())!!
        assertFalse("The same version is not an update, and nothing was refused", newerUpdatePackage(file, installed))
        @Suppress("DEPRECATION")
        assertTrue(packageFlags() and PackageManager.GET_SIGNATURES != 0)
    }

    @Test fun automaticCheckCutShortByRecreationRunsAgainAndAFinishedOneDoesNot() {
        updateCheckedAt = null
        val restoration = StateRestorationTester(compose)
        val attempts = AtomicInteger()
        val answer = CompletableDeferred<AppRelease?>()
        restoration.setContent {
            MaterialTheme { Column { AppUpdates(checkLatest = { attempts.incrementAndGet(); answer.await() }) } }
        }
        compose.waitUntil(5_000) { attempts.get() == 1 }
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { attempts.get() == 2 }
        answer.complete(AppRelease("fixture", "https://github.com/fixture.apk", 1, "0".repeat(64), "9.0"))
        compose.onNodeWithText("BuildLedger 9.0 available").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("BuildLedger 9.0 available").assertExists()
        compose.runOnIdle { assertEquals("A finished check is not repeated", 2, attempts.get()) }

        // Android ends the app in the background and gives the screen its saved state back: that is a new launch.
        compose.onNodeWithText("Later").performClick()
        updateCheckedAt = null
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { attempts.get() == 3 }
        compose.onNodeWithText("BuildLedger 9.0 available").assertExists()
    }

    @Test fun aCheckWithoutAConnectionIsTriedAgainAtTheNextStartAndNotBefore() {
        updateCheckedAt = null
        val attempts = AtomicInteger()
        try {
            compose.setContent { MaterialTheme { Column { AppUpdates(checkLatest = {
                if (attempts.incrementAndGet() == 1) throw IOException("deterministic offline fixture")
                null
            }) } } }
            compose.waitForIdle()
            compose.runOnIdle { assertEquals("A failed check does not repeat by itself", 1, attempts.get()) }
            compose.onNodeWithText("App updates").assertDoesNotExist()
            fun comeBack() {
                compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                compose.waitForIdle()
            }
            comeBack()
            compose.runOnIdle { assertEquals(2, attempts.get()) }
            comeBack()
            compose.runOnIdle { assertEquals("An answer is good for hours", 2, attempts.get()) }
        } finally { updateCheckedAt = null }
    }

    @Test fun failedCheckRetainsRetryAcrossActualActivityRecreation() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val attempts = AtomicInteger()
        fun install(activity: ComponentActivity) {
            activity.setContent {
                MaterialTheme {
                    Column { AppUpdates(manual = true, checkLatest = {
                        attempts.incrementAndGet()
                        throw IOException("deterministic recreation fixture")
                    }) }
                }
            }
        }
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity is ComponentActivity && activity.javaClass == ComponentActivity::class.java) install(activity)
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            val before = compose.activity
            compose.runOnUiThread { install(before) }
            compose.onNodeWithText("Check for updates").performClick()
            compose.onNodeWithText("Retry").assertExists()
            compose.runOnIdle { assertEquals("Initial manual check", 1, attempts.get()) }
            compose.activityRule.scenario.recreate()
            assertNotSame(before, compose.activity)
            compose.runOnIdle { assertEquals("Recreation must not check automatically", 1, attempts.get()) }
            compose.onNodeWithText("Retry").assertExists().performClick()
            compose.onNodeWithText("Retry").assertExists()
            compose.runOnIdle { assertEquals(2, attempts.get()) }
        } finally { application.unregisterActivityLifecycleCallbacks(callbacks) }
    }

}
