package io.github.iamr0s.carvex.host.mixing.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** CarWith 4.0.21 advertises its main settings action without CATEGORY_DEFAULT. */
fun MixingBrand.nativeSettingsIntent(context: Context): Intent? {
    if (!requiresNativeEntry) return null
    val pm = context.packageManager
    val settings = Intent("miui.intent.action.UCAR_APP_SETTINGS").setPackage(hostPackage)
    val activity = pm.queryIntentActivities(settings, 0).map { it.activityInfo }.firstOrNull {
        it.packageName == hostPackage && it.exported && it.enabled && it.permission.isNullOrEmpty()
    }
    return if (activity != null) settings.setComponent(ComponentName(activity.packageName, activity.name))
        else pm.getLaunchIntentForPackage(hostPackage)
}
