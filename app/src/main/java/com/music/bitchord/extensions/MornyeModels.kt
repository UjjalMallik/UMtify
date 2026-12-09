package com.music.bitchord.extensions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

internal val MornyeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = true
}

@Serializable
data class MornyeRegistryPayload(
    val version: Int = 1,
    @SerialName("updated_at") val updatedAt: String? = null,
    val name: String? = null,
    val extensions: List<MornyeRegistryEntry> = emptyList(),
)

@Serializable
data class MornyeRegistryEntry(
    val id: String,
    val name: String = "",
    @SerialName("display_name") val displayName: String = "",
    val version: String = "1.0.0",
    val description: String = "",
    @SerialName("download_url") val downloadUrl: String = "",
    val sha256: String = "",
    @SerialName("icon_url") val iconUrl: String? = null,
    val category: String = "",
    val tags: List<String> = emptyList(),
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("min_app_version") val minAppVersion: String? = null,
) {
    val label: String get() = displayName.ifBlank { name.ifBlank { id } }
}

@Serializable
data class MornyeRepositoryRecord(
    val id: String,
    val url: String,
    val name: String = "",
    val builtIn: Boolean = false,
    val refreshedAtMs: Long? = null,
    val lastError: String? = null,
    val entries: List<MornyeRegistryEntry> = emptyList(),
)

data class MornyeSignedSessionConfig(
    val namespace: String? = null,
    val baseUrl: String,
    val appVersion: String = "ext-1.0",
    val platform: String = "extension",
    val schemeLabel: String = "SPOTIFLAC-HMAC-V1",
    val headerPrefix: String = "X-Sig-",
    val timeWindowSeconds: Long = 300L,
    val bootstrapPath: String = "/bootstrap",
    val challengePath: String = "/challenge",
    val exchangePath: String = "/session/exchange",
    val refreshPath: String? = "/session/refresh",
    val callbackUrl: String = "spotiflac://session-grant",
)

data class MornyePermission(
    val networkHosts: List<String> = emptyList(),
    val storage: Boolean = false,
    val file: Boolean = false,
    val allowHttp: Boolean = false,
)

data class MornyeSettingOption(
    val value: String,
    val label: String,
)

data class MornyeSettingField(
    val key: String,
    val type: FieldType,
    val label: String,
    val defaultValue: JsonElement? = null,
    val required: Boolean = false,
    val secret: Boolean = false,
    val grantsNetwork: Boolean = false,
    val placeholder: String? = null,
    val description: String? = null,
    val options: List<MornyeSettingOption> = emptyList(),
    val action: String? = null,
) {
    enum class FieldType { TEXT, PASSWORD, NUMBER, SELECT, CHECKBOX, BUTTON }
}

data class MornyeQualityOption(
    val id: String,
    val label: String,
    val description: String = "",
    val kind: String = "lossy",
) {
    val isLossless: Boolean
        get() = kind.equals("lossless", ignoreCase = true) ||
            id.contains("LOSSLESS", ignoreCase = true) ||
            id.contains("HI_RES", ignoreCase = true) ||
            id.contains("FLAC", ignoreCase = true)

    val isSpatial: Boolean
        get() = kind.equals("spatial", ignoreCase = true) ||
            id.contains("ATMOS", ignoreCase = true) ||
            id.contains("AC4", ignoreCase = true) ||
            id.contains("AC-4", ignoreCase = true)
}

data class MornyeActionDef(
    val action: String,
    val label: String,
)

data class MornyeParsedManifest(
    val raw: JsonObject,
    val name: String,
    val displayName: String,
    val version: String,
    val description: String,
    val homepage: String?,
    val types: List<String>,
    val permissions: MornyePermission,
    val signedSession: MornyeSignedSessionConfig?,
    val signedSessionRaw: JsonObject?,
    val settings: List<MornyeSettingField>,
    val qualityOptions: List<MornyeQualityOption>,
    val globalActions: List<MornyeActionDef>,
    val capabilities: JsonObject,
) {
    val isDownloadProvider: Boolean get() = "download_provider" in types
    val isMetadataProvider: Boolean get() = "metadata_provider" in types
    val isLyricsProvider: Boolean get() = "lyrics_provider" in types
    val isLosslessCapable: Boolean get() = qualityOptions.any { it.isLossless }
    val providerKey: String get() = name.removeSuffix("-web")

    companion object {
        private val VALID_NAME = Regex("^[a-z0-9][a-z0-9_-]{0,99}$")

        fun parse(rawJson: String): MornyeParsedManifest {
            val cleaned = rawJson.trimStart('\uFEFF').trim()
            val root = MornyeJson.parseToJsonElement(cleaned) as? JsonObject
                ?: throw IllegalArgumentException("Invalid Mornye manifest.json")
            val name = root.str("name")?.trim().orEmpty()
            val displayName = root.str("displayName")?.trim()
                ?: root.str("display_name")?.trim()
                ?: name
            val version = root.str("version")?.trim().orEmpty()
            require(VALID_NAME.matches(name)) { "Invalid Mornye package name: '$name'" }
            require(displayName.isNotBlank() && version.isNotBlank()) { "Manifest missing displayName or version" }

            val types = (root["type"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty()

            val permObj = root["permissions"] as? JsonObject
            val netHosts = (permObj?.get("network") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            val allowHttp = permObj?.bool("allowHttp") == true
            val permissions = MornyePermission(
                networkHosts = netHosts,
                storage = permObj?.bool("storage") == true,
                file = permObj?.bool("file") == true,
                allowHttp = allowHttp,
            )

            val ssObj = root["signedSession"] as? JsonObject
            val signedSession = ssObj?.let { ss ->
                val baseUrl = ss.str("baseUrl")?.trim().orEmpty()
                if (baseUrl.isBlank()) null else {
                    val endpoints = ss["endpoints"] as? JsonObject
                    MornyeSignedSessionConfig(
                        namespace = ss.str("namespace"),
                        baseUrl = baseUrl.trimEnd('/'),
                        appVersion = ss.str("appVersion") ?: "$name@$version",
                        platform = ss.str("platform") ?: "extension",
                        schemeLabel = ss.str("schemeLabel") ?: "SPOTIFLAC-HMAC-V1",
                        headerPrefix = ss.str("headerPrefix") ?: "X-Sig-",
                        timeWindowSeconds = (ss["timeWindowSeconds"] as? JsonPrimitive)?.longOrNull?.coerceAtLeast(1L) ?: 300L,
                        bootstrapPath = endpoints?.str("bootstrap") ?: "/bootstrap",
                        challengePath = endpoints?.str("challenge") ?: "/challenge",
                        exchangePath = endpoints?.str("exchange") ?: "/session/exchange",
                        refreshPath = endpoints?.str("refresh"),
                        callbackUrl = ss.str("callbackUrl") ?: "spotiflac://session-grant",
                    )
                }
            }

            val settings = (root["settings"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val key = obj.str("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val rawType = obj.str("type")?.lowercase(Locale.ROOT).orEmpty()
                val options = (obj["options"] as? JsonArray).orEmpty().mapNotNull { opt ->
                    when (opt) {
                        is JsonPrimitive -> opt.contentOrNull?.let { MornyeSettingOption(it, it) }
                        is JsonObject -> opt.str("value")?.let { v ->
                            MornyeSettingOption(v, opt.str("label") ?: v)
                        }
                        else -> null
                    }
                }
                val parsedType = when (rawType) {
                    "password", "otp" -> MornyeSettingField.FieldType.PASSWORD
                    "number" -> MornyeSettingField.FieldType.NUMBER
                    "select" -> if (options.isNotEmpty()) MornyeSettingField.FieldType.SELECT else MornyeSettingField.FieldType.TEXT
                    "boolean", "checkbox" -> MornyeSettingField.FieldType.CHECKBOX
                    "button" -> MornyeSettingField.FieldType.BUTTON
                    else -> if (options.isNotEmpty()) MornyeSettingField.FieldType.SELECT else MornyeSettingField.FieldType.TEXT
                }
                MornyeSettingField(
                    key = key,
                    type = parsedType,
                    label = obj.str("label")?.takeIf { it.isNotBlank() } ?: key,
                    defaultValue = obj["default"],
                    required = obj.bool("required"),
                    secret = parsedType == MornyeSettingField.FieldType.PASSWORD || obj.bool("secret"),
                    grantsNetwork = obj.bool("grantsNetwork"),
                    placeholder = obj.str("placeholder"),
                    description = obj.str("description") ?: obj.str("help"),
                    options = options,
                    action = obj.str("action"),
                )
            }

            val capabilities = (root["capabilities"] as? JsonObject) ?: JsonObject(emptyMap())

            fun parseQualityArray(arr: JsonArray?): List<MornyeQualityOption> = arr.orEmpty().mapNotNull { el ->
                when (el) {
                    is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { id ->
                        MornyeQualityOption(id = id, label = id)
                    }
                    is JsonObject -> {
                        val id = (el.str("id") ?: el.str("value") ?: el.str("key") ?: el.str("name"))
                            ?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        MornyeQualityOption(
                            id = id,
                            label = el.str("label") ?: el.str("name") ?: id,
                            description = el.str("description").orEmpty(),
                            kind = el.str("kind") ?: "lossy",
                        )
                    }
                    else -> null
                }
            }

            val settingsQualityOptions = settings
                .filter { it.key.contains("quality", ignoreCase = true) || it.key.equals("format", ignoreCase = true) }
                .flatMap { field ->
                    field.options.mapNotNull { opt ->
                        opt.value.trim().takeIf { it.isNotBlank() }?.let { id ->
                            MornyeQualityOption(id = id, label = opt.label.ifBlank { id })
                        }
                    }
                }

            val qualityOptions = (
                parseQualityArray(root["qualityOptions"] as? JsonArray) +
                    parseQualityArray(root["qualities"] as? JsonArray) +
                    parseQualityArray(root["audioQualities"] as? JsonArray) +
                    parseQualityArray(capabilities["qualityOptions"] as? JsonArray) +
                    parseQualityArray(capabilities["qualities"] as? JsonArray) +
                    settingsQualityOptions
                ).distinctBy { it.id }

            val globalActions = (root["globalActions"] as? JsonArray).orEmpty().mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val action = obj.str("action")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MornyeActionDef(action = action, label = obj.str("label") ?: action)
            }

            return MornyeParsedManifest(
                raw = root,
                name = name,
                displayName = displayName,
                version = version,
                description = root.str("description").orEmpty(),
                homepage = root.str("homepage"),
                types = types,
                permissions = permissions,
                signedSession = signedSession,
                signedSessionRaw = ssObj,
                settings = settings,
                qualityOptions = qualityOptions,
                globalActions = globalActions,
                capabilities = capabilities,
            )
        }
    }
}

@Serializable
data class MornyeInstalledRecord(
    val id: String,
    val name: String,
    val displayName: String,
    val version: String,
    val description: String = "",
    val enabled: Boolean = true,
    val playOrder: Int = 0,
    val sha256: String = "",
    val repositoryId: String? = null,
    val iconUrl: String? = null,
    val installedAtMs: Long = System.currentTimeMillis(),
)

enum class MornyeAccessKind { NONE, VERIFICATION, LOGIN, SETTINGS }

data class MornyeAccessState(
    val kind: MornyeAccessKind = MornyeAccessKind.NONE,
    val verified: Boolean = true,
    val missingSettings: List<String> = emptyList(),
    val ready: Boolean = true,
)

data class MornyeInstalledExtension(
    val record: MornyeInstalledRecord,
    val manifest: MornyeParsedManifest,
    val access: MornyeAccessState,
    val exportedMethods: Set<String> = emptySet(),
    val lastError: String? = null,
) {
    val id: String get() = record.id
    val displayName: String get() = manifest.displayName.ifBlank { record.displayName }
    val version: String get() = manifest.version.ifBlank { record.version }
    val enabled: Boolean get() = record.enabled
    val isPlayable: Boolean
        get() = manifest.isDownloadProvider &&
            ("searchTracks" in exportedMethods || "customSearch" in exportedMethods || exportedMethods.isEmpty())
    val isReady: Boolean get() = enabled && access.ready
}

data class MornyeTrack(
    val id: String,
    val title: String,
    val artists: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
    val quality: String? = null,
    val codec: String? = null,
    val bitDepth: Int? = null,
    val sampleRateHz: Int? = null,
    val artworkUrl: String? = null,
    val isAtmos: Boolean = false,
    val raw: JsonObject = JsonObject(emptyMap()),
    val nativeIndex: Int = -1,
)

data class MornyeResolvedStream(
    val extensionId: String,
    val extensionName: String,
    val trackId: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val localFilePath: String? = null,
    val codec: String? = null,
    val bitDepth: Int? = null,
    val sampleRateHz: Int? = null,
    val bitrateKbps: Int? = null,
    val durationSec: Int? = null,
    val isAtmos: Boolean = false,
    val isLossless: Boolean = false,
    val qualityId: String = "",
    val decryptionKey: String? = null,
)

data class MornyeLyricsResult(
    val extensionId: String,
    val extensionName: String,
    val syncedLrc: String? = null,
    val plainLyrics: String? = null,
)

data class MornyeUnpackedPackage(
    val manifestJson: String,
    val manifest: MornyeParsedManifest,
    val script: String,
    val extraFiles: Map<String, ByteArray>,
    val sha256: String,
)

object MornyePackageParser {
    const val MAX_PACKAGE_BYTES = 32 * 1024 * 1024
    private const val MAX_UNPACKED_BYTES = 64L * 1024L * 1024L
    private const val MAX_SCRIPT_BYTES = 8 * 1024 * 1024
    private const val MAX_ENTRIES = 120

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun read(bytes: ByteArray): MornyeUnpackedPackage {
        if (bytes.isEmpty()) throw IllegalArgumentException("Empty extension package")
        if (bytes.size > MAX_PACKAGE_BYTES) {
            throw IllegalArgumentException("Extension package exceeds 32 MB")
        }
        val files = LinkedHashMap<String, ByteArray>()
        var totalUnpacked = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var count = 0
            while (true) {
                val entry = zis.nextEntry ?: break
                if (++count > MAX_ENTRIES) {
                    throw IllegalArgumentException("Extension archive has too many files")
                }
                val entryName = entry.name.replace('\\', '/').trimStart('/')
                if (entryName.isEmpty() || entryName.contains("..") || entryName.startsWith("/")) {
                    throw IllegalArgumentException("Unsafe path in archive: ${entry.name}")
                }
                if (entry.isDirectory) continue
                if (entryName in files) {
                    throw IllegalArgumentException("Duplicate file in archive: $entryName")
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = zis.read(buf)
                    if (n < 0) break
                    totalUnpacked += n
                    if (totalUnpacked > MAX_UNPACKED_BYTES) {
                        throw IllegalArgumentException("Unpacked extension exceeds 64 MB")
                    }
                    out.write(buf, 0, n)
                }
                files[entryName] = out.toByteArray()
            }
        }
        val manifestBytes = files["manifest.json"]
            ?: throw IllegalArgumentException("Archive is missing manifest.json at root")
        val scriptBytes = files["index.js"]
            ?: throw IllegalArgumentException("Archive is missing index.js at root")
        if (scriptBytes.size > MAX_SCRIPT_BYTES) {
            throw IllegalArgumentException("Extension index.js exceeds 8 MB")
        }
        val manifestJson = manifestBytes.decodeToString()
        val manifest = MornyeParsedManifest.parse(manifestJson)
        val script = scriptBytes.decodeToString()
        val extras = files.filterKeys { it != "manifest.json" && it != "index.js" }
        return MornyeUnpackedPackage(
            manifestJson = manifestJson,
            manifest = manifest,
            script = script,
            extraFiles = extras,
            sha256 = sha256Hex(bytes),
        )
    }

    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): List<Long> =
            v.substringBefore('-').substringBefore('+').split('.')
                .map { it.trim().toLongOrNull() ?: 0L }
        val left = parts(a)
        val right = parts(b)
        val max = maxOf(left.size, right.size)
        for (i in 0 until max) {
            val diff = left.getOrElse(i) { 0L }.compareTo(right.getOrElse(i) { 0L })
            if (diff != 0) return diff
        }
        return 0
    }
}

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

internal fun JsonObject.bool(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.booleanOrNull == true

internal fun JsonObject.intVal(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.intOrNull ?: it.doubleOrNull?.toInt() }

internal fun JsonObject.longVal(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
