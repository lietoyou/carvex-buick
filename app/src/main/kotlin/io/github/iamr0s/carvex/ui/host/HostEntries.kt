package io.github.iamr0s.carvex.ui.host

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** CarWith（及各品牌宿主）的设置入口。开发者设置不需要点版本号，直接按组件名打开。 */
object HostEntries {
    private val PACKAGES = listOf(
        "com.miui.carlink", "com.oplus.ocar", "com.vivo.car.networking", "com.samsung.android.carlink",
    )
    private val SETTINGS_ACTIONS = listOf("miui.intent.action.UCAR_APP_SETTINGS", "miui.intent.action.UCAR_SETTINGS")
    private val DEVELOPER_ACTIONS = listOf(
        "miui.intent.action.UCAR_DEVELOPER_SETTINGS", "miui.intent.action.UCAR_APP_DEVELOPER_SETTINGS",
    )
    private val DEVELOPER_NAME = Regex("(?i)develop|debug")

    /** 已安装的宿主包名；没有就返回 null。 */
    fun host(context: Context): String? = PACKAGES.firstOrNull {
        runCatching { context.packageManager.getApplicationInfo(it, 0) }.isSuccess
    }

    fun settings(context: Context, host: String): Intent? {
        val pm = context.packageManager
        for (action in SETTINGS_ACTIONS) {
            val intent = Intent(action).setPackage(host)
            val activity = pm.queryIntentActivities(intent, 0).map { it.activityInfo }.firstOrNull {
                it.packageName == host && it.exported && it.enabled && it.permission.isNullOrEmpty()
            }
            if (activity != null) return intent.setComponent(ComponentName(activity.packageName, activity.name))
        }
        return pm.getLaunchIntentForPackage(host)
    }

    /** 开发者设置：先按 action 找，找不到再扫包里带 develop/debug 的 activity。 */
    fun developer(context: Context, host: String): Intent? {
        val pm = context.packageManager
        for (action in DEVELOPER_ACTIONS) {
            val intent = Intent(action).setPackage(host)
            val activity = pm.queryIntentActivities(intent, 0).map { it.activityInfo }.firstOrNull {
                it.packageName == host && it.exported && it.enabled && it.permission.isNullOrEmpty()
            }
            if (activity != null) return intent.setComponent(ComponentName(activity.packageName, activity.name))
        }
        val activities = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(host, PackageManager.GET_ACTIVITIES).activities
        }.getOrNull() ?: return null
        val match = activities.filter { it.exported && it.enabled && it.permission.isNullOrEmpty() }
            .firstOrNull { DEVELOPER_NAME.containsMatchIn(it.name.substringAfterLast('.')) }
            ?: return null
        return Intent().setComponent(ComponentName(host, match.name))
    }
}
