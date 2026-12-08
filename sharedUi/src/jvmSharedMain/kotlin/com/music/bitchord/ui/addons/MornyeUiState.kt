package com.music.bitchord.ui.addons

/**
 * Verification / readiness state for an installed Mornye extension.
 * Pure Kotlin for `sharedUi` KMP (`jvmSharedMain`) compatibility.
 */
enum class MornyeExtensionStatus {
    Ready,
    NeedsVerifying,
    NeedsSignIn,
    Disabled,
}

data class PlayOrderExtensionItem(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val status: MornyeExtensionStatus,
    val statusLabel: String,
    val iconUrl: String? = null,
    val accentHex: Long = 0xFF7B61FF,
)

data class AddOnsUiState(
    val extensions: List<PlayOrderExtensionItem> = emptyList(),
    val isInstallingLink: Boolean = false,
    val linkError: String? = null,
    val statusBanner: String? = null,
)

data class MornyeSettingOptionUi(
    val label: String,
    val value: String,
)

data class MornyeSettingFieldUi(
    val key: String,
    val label: String,
    val type: String, // text, password, select, toggle, checkbox
    val description: String? = null,
    val placeholder: String? = null,
    val defaultValue: String = "",
    val currentValue: String = "",
    val required: Boolean = false,
    val options: List<MornyeSettingOptionUi> = emptyList(),
)

data class MornyeActionUi(
    val id: String,
    val label: String,
    val variant: String = "secondary",
    val busy: Boolean = false,
)

data class MornyeInstalledUiItem(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val author: String = "",
    val enabled: Boolean,
    val status: MornyeExtensionStatus,
    val statusLabel: String,
    val iconUrl: String? = null,
    val verifyLabel: String = "Verify",
    val needsVerify: Boolean = false,
    val needsSignIn: Boolean = false,
    val canSignOut: Boolean = false,
    val hasUpdate: Boolean = false,
    val updateVersion: String? = null,
    val isUpdating: Boolean = false,
    val isBusy: Boolean = false,
    val settingsSchema: List<MornyeSettingFieldUi> = emptyList(),
    val actions: List<MornyeActionUi> = emptyList(),
    val accentHex: Long = 0xFF7B61FF,
)

data class MornyeCatalogueUiItem(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val iconUrl: String? = null,
    val repositoryName: String = "Mornye",
    val isInstalled: Boolean = false,
    val installedVersion: String? = null,
    val hasUpdate: Boolean = false,
    val isInstalling: Boolean = false,
    val installProgress: Float? = null,
    val accentHex: Long = 0xFF7B61FF,
)

data class MornyeRepositoryUiItem(
    val url: String,
    val name: String,
    val extensionCount: Int,
    val isBuiltIn: Boolean,
    val lastError: String? = null,
)

data class MornyeExtensionsUiState(
    val installed: List<MornyeInstalledUiItem> = emptyList(),
    val available: List<MornyeCatalogueUiItem> = emptyList(),
    val repositories: List<MornyeRepositoryUiItem> = emptyList(),
    val isRefreshing: Boolean = false,
    val isImportingFile: Boolean = false,
    val repoInputError: String? = null,
    val bannerMessage: String? = null,
)
