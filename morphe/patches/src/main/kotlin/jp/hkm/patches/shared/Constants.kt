package jp.hkm.patches.shared

import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility

object Constants {
    const val GBOARD_PACKAGE_NAME = "com.google.android.inputmethod.latin"

    val COMPATIBILITY_GBOARD = Compatibility(
        name = "Gboard",
        packageName = GBOARD_PACKAGE_NAME,
        apkFileType = ApkFileType.APK,
        appIconColor = 0x1A73E8,
        targets = listOf(
            // The lifecycle hooks are resolved from the InputMethodService class hierarchy
            // instead of obfuscated class names or a fixed method order, so every target
            // is offered experimentally until a version is explicitly tested.
            AppTarget(
                version = null,
                isExperimental = true,
            )
        )
    )
}
