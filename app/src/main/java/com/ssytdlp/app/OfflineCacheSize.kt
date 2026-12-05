package com.ssytdlp.app

import java.text.NumberFormat

internal enum class OfflineCacheSize(val bytes: Long, val label: String) {
    MIB_32(32L * 1024 * 1024, "32 MiB"),
    MIB_64(64L * 1024 * 1024, "64 MiB"),
    MIB_128(128L * 1024 * 1024, "128 MiB"),
    MIB_256(256L * 1024 * 1024, "256 MiB"),
    MIB_512(512L * 1024 * 1024, "512 MiB"),
    GIB_1(1024L * 1024 * 1024, "1 GiB"),
    GIB_5(5L * 1024 * 1024 * 1024, "5 GiB"),
    GIB_20(20L * 1024 * 1024 * 1024, "20 GiB"),
    GIB_100(100L * 1024 * 1024 * 1024, "100 GiB");

    companion object {
        val DEFAULT = MIB_32
        fun fromPreference(bytes: Long?): OfflineCacheSize =
            entries.firstOrNull { it.bytes == bytes }
                ?: if (bytes == 2L * GIB_1.bytes) GIB_1 else DEFAULT
    }
}

internal fun formatOfflineCacheBytes(bytes: Long): String {
    require(bytes >= 0)
    val (unit, divisor) = when {
        bytes >= OfflineCacheSize.GIB_1.bytes -> "GiB" to OfflineCacheSize.GIB_1.bytes
        bytes >= 1024L * 1024 -> "MiB" to 1024L * 1024
        bytes >= 1024L -> "KiB" to 1024L
        else -> "B" to 1L
    }
    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
    return "${number.format(bytes.toDouble() / divisor)} $unit"
}
