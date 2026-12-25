package com.clipbridge.app.core

/**
 * Offline preset avatar catalog for ClipBridge devices (zero network / zero asset bloat).
 * Synced between paired peers inside Protocol v2 HELLO frames so both phones show
 * each other's chosen name and color/avatar on the Home dual-orb stage & Trusted Devices list.
 */
data class DeviceAvatarPreset(
    val key: String,
    val label: String,
    val glyph: String,
    val topHex: String,
    val botHex: String,
)

object DeviceAvatar {
    val PRESETS: List<DeviceAvatarPreset> = listOf(
        DeviceAvatarPreset("blue", "Ocean", "📱", "#DCEEFF", "#5B9EFF"),
        DeviceAvatarPreset("lavender", "Iris", "🔮", "#E4D4FF", "#8C78FF"),
        DeviceAvatarPreset("rider", "Rider", "🏍", "#D2F5E5", "#27C47B"),
        DeviceAvatarPreset("bolt", "Spark", "⚡", "#FFF0C2", "#FFAA1A"),
        DeviceAvatarPreset("flame", "Coral", "🔥", "#FFD9D4", "#FF6452"),
        DeviceAvatarPreset("wave", "Aqua", "🌊", "#CCF3FF", "#20B8E8"),
        DeviceAvatarPreset("star", "Plum", "⭐", "#F5D9FF", "#B85CE6"),
        DeviceAvatarPreset("leaf", "Mint", "🌿", "#D9F7DF", "#34C759"),
        DeviceAvatarPreset("moon", "Slate", "🌙", "#D7DCE8", "#65718A"),
        DeviceAvatarPreset("crown", "Gold", "👑", "#FFF3CC", "#E5A000"),
        DeviceAvatarPreset("shield", "Teal", "🛡", "#CCFAF5", "#14B8A6"),
        DeviceAvatarPreset("rocket", "Boost", "🚀", "#FFE0EC", "#F04A8A"),
    )

    fun byKey(key: String?): DeviceAvatarPreset =
        PRESETS.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: PRESETS.first()

    fun peerDefault(key: String?): DeviceAvatarPreset =
        PRESETS.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: PRESETS[1]

    /**
     * Universally trims redundant manufacturer prefixes across global Android OEMs
     * so buttons and status pills stay crisp and readable on every screen width.
     */
    fun shortDisplayName(raw: String, maxChars: Int = 13): String {
        val s = raw.trim()
        val prefixes = listOf(
            "Motorola Moto" to "Moto",
            "Samsung Galaxy" to "Galaxy",
            "Google Pixel" to "Pixel",
            "Nothing Phone" to "Phone",
            "Xiaomi Redmi" to "Redmi",
            "Xiaomi " to "",
            "OnePlus " to "",
        )
        var cleaned = s
        for ((prefix, replacement) in prefixes) {
            if (cleaned.startsWith(prefix, ignoreCase = true)) {
                cleaned = (replacement + cleaned.substring(prefix.length)).trim()
                break
            }
        }
        return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars - 1).trimEnd() + "…"
    }
}
