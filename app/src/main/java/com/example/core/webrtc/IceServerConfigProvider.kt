package com.example.core.webrtc

import android.content.Context
import com.example.BuildConfig
import org.webrtc.PeerConnection

/**
 * Replaceable STUN/TURN configuration abstraction.
 * Production TURN credentials should never be hardcoded; supply them via Secrets/BuildConfig,
 * runtime user configuration, or an ephemeral credential backend endpoint.
 */
interface IceServerConfigProvider {
    fun getIceServers(): List<PeerConnection.IceServer>
    fun hasTurnServer(): Boolean
}

data class CustomTurnSettings(
    val turnUrl: String = "",
    val username: String = "",
    val credential: String = ""
) {
    val isConfigured: Boolean
        get() = turnUrl.trim().isNotEmpty()
}

class RuntimeTurnPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): CustomTurnSettings = CustomTurnSettings(
        turnUrl = prefs.getString(KEY_TURN_URL, "").orEmpty(),
        username = prefs.getString(KEY_TURN_USER, "").orEmpty(),
        credential = prefs.getString(KEY_TURN_PASS, "").orEmpty()
    )

    fun save(settings: CustomTurnSettings) {
        prefs.edit()
            .putString(KEY_TURN_URL, settings.turnUrl.trim())
            .putString(KEY_TURN_USER, settings.username.trim())
            .putString(KEY_TURN_PASS, settings.credential.trim())
            .apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS_NAME = "holocall_ice_prefs"
        const val KEY_TURN_URL = "turn_url"
        const val KEY_TURN_USER = "turn_username"
        const val KEY_TURN_PASS = "turn_credential"
    }
}

class BuildConfigIceServerConfigProvider(
    private val stunUrlsCsv: String = BuildConfig.STUN_URLS,
    private val turnUrl: String = BuildConfig.TURN_URL,
    private val turnUsername: String = BuildConfig.TURN_USERNAME,
    private val turnCredential: String = BuildConfig.TURN_CREDENTIAL,
    private val runtimeTurnPrefs: RuntimeTurnPreferences? = null
) : IceServerConfigProvider {

    override fun getIceServers(): List<PeerConnection.IceServer> {
        val servers = mutableListOf<PeerConnection.IceServer>()

        stunUrlsCsv
            .split(",")
            .map { normalizeStunUri(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .forEach { url ->
                servers.add(PeerConnection.IceServer.builder(url).createIceServer())
            }

        if (servers.isEmpty()) {
            servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
            servers.add(PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer())
        }

        val activeTurn = resolveActiveTurn()
        if (activeTurn.isConfigured) {
            val normalizedTurn = normalizeTurnUri(activeTurn.turnUrl)
            val builder = PeerConnection.IceServer.builder(normalizedTurn)
            if (activeTurn.username.isNotBlank()) {
                builder.setUsername(activeTurn.username.trim())
            }
            if (activeTurn.credential.isNotBlank()) {
                builder.setPassword(activeTurn.credential.trim())
            }
            servers.add(builder.createIceServer())
        }

        return servers
    }

    override fun hasTurnServer(): Boolean = resolveActiveTurn().isConfigured

    private fun resolveActiveTurn(): CustomTurnSettings {
        val custom = runtimeTurnPrefs?.load()
        if (custom != null && custom.isConfigured) {
            return custom
        }
        return CustomTurnSettings(
            turnUrl = turnUrl.trim(),
            username = turnUsername.trim(),
            credential = turnCredential.trim()
        )
    }

    private fun normalizeStunUri(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("stun:") ||
            trimmed.startsWith("stuns:") ||
            trimmed.startsWith("turn:") ||
            trimmed.startsWith("turns:")
        ) {
            trimmed
        } else {
            "stun:$trimmed"
        }
    }

    private fun normalizeTurnUri(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("turn:") || trimmed.startsWith("turns:")) {
            trimmed
        } else {
            "turn:$trimmed"
        }
    }
}
