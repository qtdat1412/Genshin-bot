package com.genshin.bot

sealed class GameGuardAction {
    data object Allow : GameGuardAction()
    data class AutoPause(val reason: String) : GameGuardAction()
}

/**
 * Bảo vệ tự tạm dừng an toàn khi màn hình khóa/tắt hoặc người dùng thoát khỏi cửa sổ Genshin Impact,
 * ngăn bot tự bấm lung tung vào Màn hình chính / Cài đặt / Tin nhắn.
 */
class ForegroundGameGuard(
    private val selfPackage: String = DEFAULT_SELF_PACKAGE
) {
    var lastGamePackage: String? = null
        private set

    var lastForegroundPackage: String? = null
        private set

    var sawGenshinInCurrentSession: Boolean = false
        private set

    fun onSessionStarted() {
        sawGenshinInCurrentSession = isGenshinPackage(lastForegroundPackage)
    }

    fun onSessionStopped() {
        sawGenshinInCurrentSession = false
    }

    fun onScreenLockedOrOff(isBotRunning: Boolean): GameGuardAction {
        if (!isBotRunning) return GameGuardAction.Allow
        return GameGuardAction.AutoPause("Màn hình khóa/tắt — đã tự tạm dừng")
    }

    fun onForegroundPackageChanged(
        packageName: String?,
        isBotRunning: Boolean,
        strictGameOnly: Boolean = false
    ): GameGuardAction {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty()) return GameGuardAction.Allow
        if (isIgnoredTransientPackage(pkg, selfPackage)) {
            return GameGuardAction.Allow
        }

        lastForegroundPackage = pkg
        if (isGenshinPackage(pkg)) {
            lastGamePackage = pkg
            sawGenshinInCurrentSession = true
            return GameGuardAction.Allow
        }

        if (!isBotRunning) return GameGuardAction.Allow

        // Nếu đã từng ở trong game trong phiên này (hoặc bật chế độ chặt cho Bí cảnh),
        // chuyển sang ứng dụng khác (Màn hình chính, Cài đặt, Chat...) sẽ tự tạm dừng ngay.
        if (sawGenshinInCurrentSession || strictGameOnly) {
            return GameGuardAction.AutoPause("Rời cửa sổ game — đã tự tạm dừng")
        }

        return GameGuardAction.Allow
    }

    companion object {
        const val DEFAULT_SELF_PACKAGE = "com.genshin.bot"

        val GENSHIN_PACKAGES: Set<String> = setOf(
            "com.miHoYo.GenshinImpact",
            "com.miHoYo.Yuanshen",
            "com.miHoYo.ys.bilibili",
            "com.miHoYo.GenshinImpact.samsung",
            "com.miHoYo.cloudgames.genshinimpact",
            "com.HoYoverse.CloudGames.GenshinImpact"
        )

        private val TRANSIENT_SYSTEM_PACKAGES: Set<String> = setOf(
            "android",
            "com.android.systemui"
        )

        fun isGenshinPackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            return packageName.trim() in GENSHIN_PACKAGES
        }

        fun isIgnoredTransientPackage(packageName: String, selfPackage: String): Boolean {
            if (packageName == selfPackage) return true
            if (packageName in TRANSIENT_SYSTEM_PACKAGES) return true
            val lower = packageName.lowercase()
            return lower.contains("inputmethod") ||
                lower.contains("keyboard") ||
                lower.contains("gboard")
        }
    }
}
