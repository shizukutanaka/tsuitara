package dev.tsuitara.geo

object MonitoringRestore {
    const val BOOT_COMPLETED_ACTION = "android.intent.action.BOOT_COMPLETED"
    const val MY_PACKAGE_REPLACED_ACTION = "android.intent.action.MY_PACKAGE_REPLACED"
    const val LOCATION_MODE_CHANGED_ACTION = "android.location.MODE_CHANGED"

    fun shouldRestore(action: String?): Boolean =
        action == BOOT_COMPLETED_ACTION || action == MY_PACKAGE_REPLACED_ACTION

    fun shouldRestoreLocationMode(action: String?, locationEnabled: Boolean): Boolean =
        action == LOCATION_MODE_CHANGED_ACTION && locationEnabled
}
