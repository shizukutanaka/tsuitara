package dev.tsuitara.geo

object MonitoringRestore {
    const val BOOT_COMPLETED_ACTION = "android.intent.action.BOOT_COMPLETED"
    const val MY_PACKAGE_REPLACED_ACTION = "android.intent.action.MY_PACKAGE_REPLACED"

    fun shouldRestore(action: String?): Boolean =
        action == BOOT_COMPLETED_ACTION || action == MY_PACKAGE_REPLACED_ACTION
}
