package com.dynorixz.smarthome.alice

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

internal enum class LauncherIcon(val alias: String) {
    HOME("HomeLauncher"), ALICE("AliceLauncher"),
}

internal data class LauncherIcons(val home: Boolean, val alice: Boolean)

/** PackageManager is the source of truth, including changes made outside this screen. */
internal class LauncherVisibility(context: Context) {
    private val packageName = context.packageName
    private val manager = context.packageManager

    fun current() = LauncherIcons(visible(LauncherIcon.HOME), visible(LauncherIcon.ALICE))

    @Suppress("DEPRECATION")
    fun visible(icon: LauncherIcon): Boolean {
        val component = component(icon)
        return when (manager.getComponentEnabledSetting(component)) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT ->
                manager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS).enabled
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }
    }

    fun setVisible(icon: LauncherIcon, visible: Boolean): LauncherIcons {
        manager.setComponentEnabledSetting(
            component(icon),
            if (visible) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        return current()
    }

    fun restore(): LauncherIcons {
        setVisible(LauncherIcon.HOME, true)
        return setVisible(LauncherIcon.ALICE, true)
    }

    private fun component(icon: LauncherIcon) = ComponentName(packageName, "$packageName.${icon.alias}")
}
