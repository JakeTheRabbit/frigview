package io.frigview.app

import kotlinx.serialization.Serializable

@Serializable
enum class SecurityMode {
    DAY, NIGHT
}

@Serializable
data class CustomHeader(
    val key: String = "",
    val value: String = "",
)

@Serializable
data class SiteConfig(
    val id: String,
    val name: String,
    val baseUrl: String = "",
    val externalUrl: String = "",
    val rtspBaseUrl: String = "",
    val username: String = "",
    val password: String = "",
    val customHeaders: List<CustomHeader> = emptyList(),
    val proxyBasicUser: String = "",
    val proxyBasicPass: String = "",
    val clientCertPath: String = "",
    val clientCertPassword: String = "",
    /** Certificates the user accepted by hand: "host:port" to SHA-256 fingerprint. */
    val trustedCerts: Map<String, String> = emptyMap(),
    /** The user agreed to send logins without encryption inside their own network. */
    val allowHttp: Boolean = false,
    val haUrl: String = "",
    val haExternalUrl: String = "",
    val haToken: String = "",
    val haCustomHeaders: List<CustomHeader> = emptyList(),
    val alarmsEntity: String = "",
    val floodlightsEntity: String = "",
    val indoorLightsEntity: String = "",
    val lockEntity: String = "",
    val lockEntityLabel: String = "Front door",
    val secondLockEntity: String = "",
    val secondLockEntityLabel: String = "Entrance door",
    val alarmPanelEntity: String = "",
    val ttsScriptEntity: String = "",
    val outdoorCameras: List<String> = emptyList(),
    /** Cameras explicitly picked for the zero-scroll Home console (empty = outdoor cameras). */
    val homeCameras: List<String> = emptyList(),
    /** Per-camera relative size on the Home console ("SMALL", "NORMAL", "BIG", "WIDE"). */
    val homeCameraSizes: Map<String, String> = emptyMap(),
    /** Optional per-camera Home Assistant light/floodlight entities (cameraId -> entity_id). */
    val cameraLightEntities: Map<String, String> = emptyMap(),
    /** Optional per-camera Home Assistant siren entities (cameraId -> entity_id). */
    val cameraSirenEntities: Map<String, String> = emptyMap(),
    val notificationsEnabled: Boolean = true,
    /** Camera passwords that Frigate only knows by name, such as FRIGATE_CAM_PASS. Used for talking. */
    val cameraPasswords: Map<String, String> = emptyMap(),
) {
    fun hasAnyUrl(): Boolean = baseUrl.isNotBlank() || externalUrl.isNotBlank()
    fun hasHaConfigured(): Boolean = haToken.isNotBlank() && (haUrl.isNotBlank() || haExternalUrl.isNotBlank())
}

data class CameraInfo(
    val id: String,
    val label: String,
    val subStream: String,
    val mainStream: String,
    val isOutdoor: Boolean,
    val groups: List<String> = emptyList(),
    val zones: List<String> = emptyList(),
    val hasPtz: Boolean = false,
    val features: Map<String, Boolean> = emptyMap(),
    /** The camera's own network address, when Frigate gives it. */
    val address: String = "",
)

data class RecordingSegment(
    val startMs: Long,
    val endMs: Long,
    val trimmedMs: Long = 0L,
)

data class HaSecuritySnapshot(
    val connected: Boolean = false,
    /** Null in all of these is "not known", which is never the same as off. */
    val alarmsOn: Boolean? = null,
    val floodlightsOn: Boolean? = null,
    val indoorLightsOn: Boolean? = null,
    val lockLocked: Boolean? = null,
    val secondLockLocked: Boolean? = null,
    val cameraLightsOn: Map<String, Boolean> = emptyMap(),
    val cameraSirensOn: Map<String, Boolean> = emptyMap(),
    val alarmPanelState: String? = null,
    val busy: Boolean = false,
    /** Why there is no connection, when that is something to put right in Settings. */
    val problem: String? = null,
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
    val retainIndefinitely: Boolean = false,
    val zones: List<String> = emptyList(),
)

data class FrigateStats(
    val detectorInferenceMs: Map<String, Double> = emptyMap(),
    val storageUsedGb: Double? = null,
    val storageFreeGb: Double? = null,
    val storageTotalGb: Double? = null,
    val cameraFps: Map<String, Double> = emptyMap(),
    val offlineCameras: List<String> = emptyList(),
)

@Serializable
data class AllowedPlate(
    val plate: String,
    val label: String = "",
    val notifyOnMatch: Boolean = false,
    /** Null means every server. Entries saved before this existed are like that. */
    val siteId: String? = null,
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
    val entityType: String = "vehicle", // "vehicle" or "person"
    val plate: String? = null,
    val subLabel: String? = null,
    val notifyOnMatch: Boolean = false,
)

data class KnownEntityMatch(
    val label: String,
    val notifyOnMatch: Boolean,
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
    val endTimeSec: Long? = null,
)

/**
 * Which of a server's events have been looked at: all up to [until] in Frigate's own time, and [recent] by ID.
 * [startedAt] is when alerts were switched on, for as long as the server hasn't been reached since.
 */
@Serializable
data class AlertProgress(val until: Double, val recent: List<String> = emptyList(), val startedAt: Double? = null)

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
    val snoozeUntilEpochSec: Long = 0L,
    val snoozedCameras: Map<String, Long> = emptyMap(),
)

@Serializable
data class AppSettings(
    val settingsVersion: Int = 0,
    val sites: List<SiteConfig> = listOf(defaultPrimarySite()),
    val activeSiteId: String = "primary",
    val gridColumns: Int = 2,
    val autoBringActiveToTop: Boolean = true,
    val ecoMode: Boolean = false,
    val securityMode: SecurityMode = SecurityMode.DAY,
    val notifPrefs: NotificationPrefs = NotificationPrefs(),
    val allowedPlates: List<AllowedPlate> = emptyList(),
    val allowedCars: List<AllowedCar> = emptyList(),
    val pendingAlerts: List<PendingAlert> = emptyList(),
    val biometricLockEnabled: Boolean = false,
    val favoriteCameras: List<String> = emptyList(), // "siteId:cameraId"
    val hiddenCameras: Set<String> = emptySet(), // "siteId:cameraId" hidden from main live view
    val customCameraOrder: Map<String, List<String>> = emptyMap(), // siteId -> ordered cameraIds
    /** By server. Lets alerts pick up where they were after a restart or a lost connection. */
    val alertProgress: Map<String, AlertProgress> = emptyMap(),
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
