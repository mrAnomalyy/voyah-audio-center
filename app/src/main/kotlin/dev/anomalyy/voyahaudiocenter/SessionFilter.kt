package dev.anomalyy.voyahaudiocenter

import android.media.AudioAttributes

/** Metadata required to decide whether a MediaSession belongs in Voyah Audio Center. */
data class SessionInfo(
    val pkg: String,
    /** AudioAttributes.USAGE_* of the session, null when unknown. */
    val usage: Int?,
    val hasTitle: Boolean
)

/**
 * Filters real media streams from phone calls, voice assistants, and navigation prompts.
 * On VOYAH H53, Bluetooth (`com.android.bluetooth`) and OEM multimedia (`com.voyah.multimedia`)
 * may report empty metadata while paused or before AVRCP tags arrive, so they are allowed untitled.
 */
object SessionFilter {

    /** Packages hidden by default (toggleable in Settings). */
    val DEFAULT_HIDDEN: Set<String> = setOf(
        "com.microsoft.teams",
        "us.zoom.videomeetings",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.meetings",
        "com.cisco.webex.meetings",
        "com.skype.raider",
        "com.google.android.dialer",
        "com.android.dialer",
        "com.android.car.dialer",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.server.telecom",
        "com.voyah.btphone",
    )

    /** Packages allowed to appear even when title metadata is empty. */
    val ALLOW_UNTITLED_PACKAGES: Set<String> = setOf(
        "com.android.bluetooth",
        "com.voyah.multimedia",
    )

    private val IGNORED_USAGES = setOf(
        AudioAttributes.USAGE_VOICE_COMMUNICATION,
        AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
    )

    /** User overrides always beat defaults. */
    fun isVisible(pkg: String, overrides: Map<String, Boolean>): Boolean =
        overrides[pkg] ?: (pkg !in DEFAULT_HIDDEN)

    fun isCall(usage: Int?): Boolean = usage != null && usage in IGNORED_USAGES

    fun allowsUntitled(pkg: String, overrides: Map<String, Boolean>): Boolean =
        pkg in ALLOW_UNTITLED_PACKAGES || overrides[pkg] == true

    /**
     * Whether a session may be kept in [MediaMemory] even though its title is
     * still empty. On VOYAH, Bluetooth (`com.android.bluetooth`) and the OEM
     * player often carry no AVRCP tags yet, so without this their last state
     * would be forgotten and the source would vanish from the widget after a
     * car restart. Callers that already pass user overrides should use
     * [allowsUntitled] instead.
     */
    fun isRememberable(pkg: String, hasTitle: Boolean): Boolean =
        hasTitle || pkg in ALLOW_UNTITLED_PACKAGES

    fun isMedia(info: SessionInfo, overrides: Map<String, Boolean>): Boolean =
        isVisible(info.pkg, overrides) &&
            !isCall(info.usage) &&
            (info.hasTitle || allowsUntitled(info.pkg, overrides))

    fun friendlySourceName(pkg: String, resolvedLabel: String?): String = when (pkg) {
        "com.android.bluetooth" -> "Bluetooth Audio"
        "com.voyah.multimedia" -> "Voyah BT / USB"
        "ru.yandex.music" -> "Яндекс Музыка"
        "com.apple.android.music" -> "Apple Music"
        "com.aimp.player" -> "AIMP"
        "com.maxmpz.audioplayer" -> "Poweramp"
        "ru.yandex.yandexmaps" -> "Яндекс Карты"
        else -> resolvedLabel?.takeIf { it.isNotBlank() } ?: pkg.substringAfterLast('.')
    }
}
