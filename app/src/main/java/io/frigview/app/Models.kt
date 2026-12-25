package io.frigview.app

import kotlinx.serialization.Serializable

@Serializable
enum class SecurityMode {
    DAY, NIGHT
}

@Serializable
data class SiteConfig(
    val id: String,
    val name: String,
    val baseUrl: String = "",
    val rtspBaseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val haUrl: String = "",
    val haToken: String = "",
    val alarmsEntity: String = "",
    val floodlightsEntity: String = "",
    val indoorLightsEntity: String = "",
    val lockEntity: String = "",
    val alarmPanelEntity: String = "",
    val ttsScriptEntity: String = "",
    val outdoorCameras: List<String> = emptyList(),
    val notificationsEnabled: Boolean = true,
)

data class CameraInfo(
    val id: String,
    val label: String,
    val subStream: String,
    val mainStream: String,
    val isOutdoor: Boolean,
    val groups: List<String> = emptyList(),
    val hasPtz: Boolean = false,
)

data class RecordingSegment(
    val startTime: Long,
    val endTime: Long,
)

data class HaSecuritySnapshot(
    val connected: Boolean = false,
    val alarmsOn: Boolean = false,
    val floodlightsOn: Boolean = false,
    val indoorLightsOn: Boolean = false,
    val lockLocked: Boolean? = null,
    val alarmPanelState: String? = null,
    val busy: Boolean = false,
)

data class FrigateEvent(
    val id: String,
    val siteId: String,
    val camera: String,
    val label: String,
    val subLabel: String? = null,
    val plate: String? = null,
    val boxNorm: List<Float>? = null,
    val startTime: Double,
    val endTime: Double? = null,
    val description: String? = null,
    val hasClip: Boolean = true,
    val hasSnapshot: Boolean = true,
)

@Serializable
data class AllowedPlate(
    val plate: String,
    val label: String = "",
)

@Serializable
data class AllowedCar(
    val id: String,
    val label: String,
    val siteId: String,
    val camera: String? = null,
    val isParked: Boolean = false,
    val imagePath: String = "",
    val boxNorm: List<Float>? = null,
    val signature: List<Float>? = null,
)

@Serializable
data class PendingAlert(
    val id: String,
    val siteId: String,
    val siteName: String = "",
    val camera: String,
    val kindLabel: String,
    val isPerson: Boolean,
    val plate: String? = null,
    val description: String? = null,
    val timestampSec: Long,
    val eventId: String? = null,
    val boxNorm: List<Float>? = null,
    val thumbPath: String? = null,
)

@Serializable
data class NotificationPrefs(
    val enabled: Boolean = false,
    val outdoorOnly: Boolean = true,
    val peopleEnabled: Boolean = true,
    val vehiclesEnabled: Boolean = true,
    val otherObjectsEnabled: Boolean = false,
    val nightModeOnly: Boolean = false,
    val nightStartHour: Int = 18,
    val nightEndHour: Int = 6,
    val gentleSound: Boolean = true,
    val vibrate: Boolean = true,
    val pollIntervalSecs: Int = 5,
    val mutedCameras: Set<String> = emptySet(),
)

@Serializable
data class AppSettings(
    val sites: List<SiteConfig> = listOf(defaultPrimarySite()),
    val activeSiteId: String = "primary",
    val gridColumns: Int = 2,
    val autoBringActiveToTop: Boolean = true,
    val securityMode: SecurityMode = SecurityMode.DAY,
    val notifPrefs: NotificationPrefs = NotificationPrefs(),
    val allowedPlates: List<AllowedPlate> = emptyList(),
    val allowedCars: List<AllowedCar> = emptyList(),
    val pendingAlerts: List<PendingAlert> = emptyList(),
) {
    fun activeSite(): SiteConfig =
        sites.firstOrNull { it.id == activeSiteId } ?: sites.firstOrNull() ?: defaultPrimarySite()

    fun siteById(id: String): SiteConfig? = sites.firstOrNull { it.id == id }
}

fun defaultPrimarySite() = SiteConfig(
    id = "primary",
    name = "My Frigate",
)

fun friendlyCameraName(camera: String): String =
    camera.split('_', '-')
        .filter { it.isNotBlank() }
        .joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        }
        .ifBlank { camera }
