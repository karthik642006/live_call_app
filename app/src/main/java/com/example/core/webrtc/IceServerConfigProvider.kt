package com.example.core.webrtc

import com.example.BuildConfig
import org.webrtc.PeerConnection

/**
 * Replaceable STUN/TURN configuration abstraction.
 * Production TURN credentials should never be hardcoded; supply them via Secrets/BuildConfig
 * or fetch ephemeral time-limited credentials from a future backend API.
 */
interface IceServerConfigProvider {
    fun getIceServers(): List<PeerConnection.IceServer>
    fun hasTurnServer(): Boolean
}

class BuildConfigIceServerConfigProvider(
    private val stunUrlsCsv: String = BuildConfig.STUN_URLS,
    private val turnUrl: String = BuildConfig.TURN_URL,
    private val turnUsername: String = BuildConfig.TURN_USERNAME,
    private val turnCredential: String = BuildConfig.TURN_CREDENTIAL
) : IceServerConfigProvider {

    override fun getIceServers(): List<PeerConnection.IceServer> {
        val servers = mutableListOf<PeerConnection.IceServer>()

        stunUrlsCsv
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { url ->
                servers.add(PeerConnection.IceServer.builder(url).createIceServer())
            }

        if (servers.isEmpty()) {
            servers.add(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
            )
            servers.add(
                PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer()
            )
        }

        if (hasTurnServer()) {
            val builder = PeerConnection.IceServer.builder(turnUrl.trim())
            if (turnUsername.isNotBlank()) {
                builder.setUsername(turnUsername.trim())
            }
            if (turnCredential.isNotBlank()) {
                builder.setPassword(turnCredential.trim())
            }
            servers.add(builder.createIceServer())
        }

        return servers
    }

    override fun hasTurnServer(): Boolean = turnUrl.trim().isNotEmpty()
}
