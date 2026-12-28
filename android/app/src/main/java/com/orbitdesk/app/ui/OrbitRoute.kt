package com.orbitdesk.app.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import com.orbitdesk.core.design.components.OrbitNavItem

/**
 * Authoritative route catalog covering all 20 required OrbitDesk 1.0 screens.
 */
object OrbitRoute {
    // 1. Splash & secure init
    const val SPLASH = "splash"

    // 2. Onboarding & privacy choices
    const val ONBOARDING = "onboarding"

    // 3. Home bento dashboard (Primary tab 1)
    const val HOME = "home"

    // 4. Provider catalog
    const val PROVIDERS = "providers"

    // 5. Add-account wizard
    const val ADD_ACCOUNT = "add_account"

    // 6. Account list & account detail
    const val ACCOUNTS = "accounts"
    const val ACCOUNT_DETAIL = "account_detail"

    // 7. Isolated provider workspace / chat (Primary tab 2)
    const val WORKSPACE = "workspace"

    // 8. Broadcast target selection
    const val BROADCAST_TARGETS = "broadcast_targets"

    // 9. Broadcast composer & progress
    const val BROADCAST = "broadcast"

    // 10. Compare setup & results
    const val COMPARE = "compare"

    // M5.4: AI Collaboration Workspace (Workspaces, RBAC Members, Channels/DMs, Shared AI Sessions)
    const val COLLABORATION = "collaboration"

    // M5.5: Secure Private File Sharing Library, Upload Recovery, Permissions & Activity
    const val FILES = "files"

    // M5.6/M5.7: Voice & Video Meetings (WebRTC / LiveKit SFU + Optional AI Meeting Assistant)
    const val MEETINGS = "meetings"

    // 11. Notes list & editor (Library tab 3)
    const val LIBRARY = "library"
    const val NOTES = "notes"
    const val NOTE_EDITOR = "note_editor"

    // 12. Prompt template library & editor
    const val PROMPTS = "prompts"
    const val PROMPT_EDITOR = "prompt_editor"

    // 13–15. Network Center (Overview, Proxy Manager, VPN Control Center)
    const val NETWORK = "network"
    const val PROXY_MANAGER = "proxy_manager"
    const val VPN_CENTER = "vpn_center"

    // 16. Privacy / PIN / biometric vault
    const val PRIVACY = "privacy"

    // 17. Backup / export / import
    const val BACKUP = "backup"

    // 18. Diagnostics
    const val DIAGNOSTICS = "diagnostics"

    // 19. Settings & About (+ More hub on Primary tab 4)
    const val MORE = "more"
    const val SETTINGS = "settings"
    const val CLOUD_CONFIG = "cloud_config"

    val allScreenRoutes: List<String> = listOf(
        SPLASH,
        ONBOARDING,
        HOME,
        PROVIDERS,
        ADD_ACCOUNT,
        ACCOUNTS,
        ACCOUNT_DETAIL,
        WORKSPACE,
        BROADCAST_TARGETS,
        BROADCAST,
        COMPARE,
        COLLABORATION,
        FILES,
        MEETINGS,
        LIBRARY,
        NOTES,
        NOTE_EDITOR,
        PROMPTS,
        PROMPT_EDITOR,
        NETWORK,
        PROXY_MANAGER,
        VPN_CENTER,
        PRIVACY,
        BACKUP,
        DIAGNOSTICS,
        MORE,
        SETTINGS,
        CLOUD_CONFIG,
    )

    val primaryNavItems: List<OrbitNavItem> = listOf(
        OrbitNavItem(route = HOME, label = "Home", icon = Icons.Outlined.Home),
        OrbitNavItem(route = WORKSPACE, label = "Workspace", icon = Icons.Outlined.AutoAwesome),
        OrbitNavItem(route = LIBRARY, label = "Library", icon = Icons.Outlined.Bookmarks),
        OrbitNavItem(route = MORE, label = "More", icon = Icons.Outlined.GridView),
    )

    fun showsPrimaryChrome(route: String?): Boolean =
        route in setOf(HOME, WORKSPACE, LIBRARY, MORE)
}

/**
 * Interactive visual state mode for verifying normal, loading, empty, and error UI contracts.
 */
enum class OrbitSurfacePreviewMode(val label: String) {
    Normal("Live Shell"),
    Loading("Loading"),
    Empty("Empty"),
    Error("Error"),
}

data class OrbitCatalogProviderUi(
    val key: String,
    val name: String,
    val tagline: String,
    val category: String,
    val capabilityLabel: String,
    val integrationNote: String,
    val isOfficialApi: Boolean,
)

val OrbitSeedCatalogProviders: List<OrbitCatalogProviderUi> = listOf(
    OrbitCatalogProviderUi(
        key = "chatgpt",
        name = "ChatGPT",
        tagline = "OpenAI models & reasoning",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "Tier-1 official OpenAI API (M5); web session gated on M4.",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "gemini",
        name = "Gemini",
        tagline = "Google multimodal AI",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "Official Gemini REST/SSE API (M5); web session gated on M4.",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "claude",
        name = "Claude",
        tagline = "Anthropic coding & analysis",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "Official Anthropic Messages API (M5); web session gated on M4.",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "deepseek",
        name = "DeepSeek",
        tagline = "Deep reasoning assistant",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "OpenAI-compatible official API (M5).",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "grok",
        name = "Grok",
        tagline = "xAI real-time models",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "OpenAI-compatible xAI API (M5).",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "perplexity",
        name = "Perplexity",
        tagline = "Grounded AI answer engine",
        category = "Popular",
        capabilityLabel = "Official API",
        integrationNote = "OpenAI-compatible Sonar API (M5).",
        isOfficialApi = true,
    ),
    OrbitCatalogProviderUi(
        key = "muse",
        name = "Muse",
        tagline = "Multi-agent AI workspace",
        category = "Web Gate",
        capabilityLabel = "Web (M4 Gate)",
        integrationNote = "Requires verified MULTI_PROFILE isolation (M4).",
        isOfficialApi = false,
    ),
    OrbitCatalogProviderUi(
        key = "manus",
        name = "Manus",
        tagline = "Autonomous AI agent",
        category = "Web Gate",
        capabilityLabel = "Web (M4 Gate)",
        integrationNote = "Requires verified MULTI_PROFILE isolation (M4).",
        isOfficialApi = false,
    ),
)
