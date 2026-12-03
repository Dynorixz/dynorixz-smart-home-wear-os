package com.dynorixz.smarthome.alice

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LauncherVisibilityTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val manager get() = context.packageManager
    private val visibility get() = LauncherVisibility(context)
    private fun component(name: String) = ComponentName(context.packageName, "${context.packageName}.$name")

    @Test fun defaultLaunchersAreAliasesAndBothAreVisible() {
        assertEquals(LauncherIcons(home = true, alice = true), visibility.current())
        @Suppress("DEPRECATION")
        val launchers = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0)
        assertEquals(setOf("${context.packageName}.HomeLauncher", "${context.packageName}.AliceLauncher"),
            launchers.map { it.activityInfo.name }.toSet())
    }

    @Suppress("DEPRECATION")
    @Test fun hidingHomeLeavesAliceAndAllActualActivitiesEnabled() {
        assertEquals(LauncherIcons(home = false, alice = true), visibility.setVisible(LauncherIcon.HOME, false))
        assertTrue(manager.getActivityInfo(component("MainActivity"), 0).enabled)
        assertTrue(manager.getActivityInfo(component("alice.AliceActivity"), 0).enabled)
        assertTrue(manager.getServiceInfo(component("alice.AliceAssistantService"), 0).enabled)
    }

    @Test fun bothIconsCanBeHiddenAndRestoredWithoutDisablingTheApp() {
        visibility.setVisible(LauncherIcon.ALICE, false)
        assertEquals(LauncherIcons(home = false, alice = false), visibility.setVisible(LauncherIcon.HOME, false))
        assertTrue(manager.getApplicationInfo(context.packageName, 0).enabled)
        assertEquals(LauncherIcons(home = true, alice = true), visibility.restore())
    }

    @Test fun externalComponentChangesAreReadInsteadOfAnOutdatedPreference() {
        manager.setComponentEnabledSetting(component("AliceLauncher"), PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        assertFalse(visibility.current().alice)
        manager.setComponentEnabledSetting(component("AliceLauncher"), PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP)
        assertTrue(visibility.current().alice)
    }
}
