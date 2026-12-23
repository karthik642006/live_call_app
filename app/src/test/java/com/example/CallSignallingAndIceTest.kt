package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.room.JoinRoomValidationError
import com.example.core.room.RoomManager
import com.example.core.room.RoomValidationException
import com.example.core.signalling.IceCandidateModel
import com.example.core.signalling.PeerRole
import com.example.core.signalling.RoomSession
import com.example.core.signalling.RoomStatus
import com.example.core.signalling.SessionDescriptionModel
import com.example.core.signalling.SignallingService
import com.example.core.webrtc.BuildConfigIceServerConfigProvider
import com.example.core.webrtc.CustomTurnSettings
import com.example.core.webrtc.RuntimeTurnPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CallSignallingAndIceTest {

    @Test
    fun iceConfigProviderNormalizesMissingStunAndTurnSchemes() {
        val provider = BuildConfigIceServerConfigProvider(
            stunUrlsCsv = "stun:stun.l.google.com:19302, stun1.l.google.com:19302, stun.l.google.com:19302",
            turnUrl = "relay.example.com:3478?transport=udp",
            turnUsername = "holo",
            turnCredential = "secret"
        )
        val servers = provider.getIceServers()
        assertTrue(provider.hasTurnServer())
        assertEquals(3, servers.size)
        assertTrue(servers[0].urls.contains("stun:stun.l.google.com:19302"))
        assertTrue(servers[1].urls.contains("stun:stun1.l.google.com:19302"))
        assertTrue(servers[2].urls.contains("turn:relay.example.com:3478?transport=udp"))
        assertEquals("holo", servers[2].username)
        assertEquals("secret", servers[2].password)
    }

    @Test
    fun runtimeTurnPreferencesOverrideAndClearCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = RuntimeTurnPreferences(context)
        prefs.clear()

        val provider = BuildConfigIceServerConfigProvider(
            stunUrlsCsv = "stun:stun.l.google.com:19302",
            turnUrl = "",
            turnUsername = "",
            turnCredential = "",
            runtimeTurnPrefs = prefs
        )
        assertFalse(provider.hasTurnServer())

        prefs.save(
            CustomTurnSettings(
                turnUrl = "turns:turn.holo.test:5349",
                username = "user1",
                credential = "pass1"
            )
        )
        assertTrue(provider.hasTurnServer())
        val turnServer = provider.getIceServers().last()
        assertTrue(turnServer.urls.contains("turns:turn.holo.test:5349"))
        assertEquals("user1", turnServer.username)

        prefs.clear()
        assertFalse(provider.hasTurnServer())
    }

    @Test
    fun roomManagerCreatesRoomAtomicallyWithOfferAndAcceptsJoin() = runTest {
        val fake = FakeSignallingService()
        val roomManager = RoomManager(fake)

        val created = roomManager.allocateUniqueRoomCode().getOrThrow()
        val offer = SessionDescriptionModel(type = "offer", sdp = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\n")
        roomManager.createRoomWithOffer(created.roomId, created.callerTag, offer).getOrThrow()

        val joined = roomManager.validateRoomForJoin(created.roomId).getOrThrow()
        assertEquals(created.roomId, joined.roomId)
        assertEquals(RoomStatus.WAITING, joined.status)
        assertNotNull(joined.offer)
        assertEquals(offer.sdp, joined.offer?.sdp)

        fake.markIncomingCall(created.roomId, "rx_receiver12345678").getOrThrow()
        val fullError = roomManager.validateRoomForJoin(created.roomId).exceptionOrNull() as? RoomValidationException
        assertEquals(JoinRoomValidationError.ALREADY_FULL, fullError?.reason)
    }

    private class FakeSignallingService : SignallingService {
        private val rooms = linkedMapOf<String, RoomSession>()
        private val roomFlows = linkedMapOf<String, MutableStateFlow<RoomSession?>>()

        override suspend fun createRoom(
            roomId: String,
            callerTag: String,
            expiresAtMillis: Long,
            offer: SessionDescriptionModel?
        ): Result<Unit> {
            val session = RoomSession(
                roomId = roomId,
                status = RoomStatus.WAITING,
                callerTag = callerTag,
                offer = offer,
                expiresAtMillis = expiresAtMillis
            )
            rooms[roomId] = session
            roomFlows.getOrPut(roomId) { MutableStateFlow(session) }.value = session
            return Result.success(Unit)
        }

        override suspend fun getRoom(roomId: String): Result<RoomSession?> =
            Result.success(rooms[roomId])

        override suspend fun publishOffer(roomId: String, offer: SessionDescriptionModel): Result<Unit> {
            val cur = rooms[roomId] ?: return Result.failure(IllegalStateException("missing"))
            rooms[roomId] = cur.copy(offer = offer)
            return Result.success(Unit)
        }

        override suspend fun markIncomingCall(roomId: String, receiverToken: String): Result<Unit> {
            val cur = rooms[roomId] ?: return Result.failure(IllegalStateException("missing"))
            rooms[roomId] = cur.copy(status = RoomStatus.RINGING, receiverToken = receiverToken)
            return Result.success(Unit)
        }

        override suspend fun markAcceptingCall(roomId: String, receiverToken: String): Result<Unit> {
            val cur = rooms[roomId] ?: return Result.failure(IllegalStateException("missing"))
            rooms[roomId] = cur.copy(status = RoomStatus.ACCEPTING)
            return Result.success(Unit)
        }

        override suspend fun publishAnswer(
            roomId: String,
            receiverToken: String,
            answer: SessionDescriptionModel
        ): Result<Unit> {
            val cur = rooms[roomId] ?: return Result.failure(IllegalStateException("missing"))
            rooms[roomId] = cur.copy(status = RoomStatus.CONNECTING, answer = answer)
            return Result.success(Unit)
        }

        override suspend fun rejectCall(roomId: String, receiverToken: String): Result<Unit> = Result.success(Unit)

        override suspend fun updateStatus(roomId: String, status: RoomStatus): Result<Unit> {
            val cur = rooms[roomId] ?: return Result.success(Unit)
            rooms[roomId] = cur.copy(status = status)
            return Result.success(Unit)
        }

        override suspend fun sendIceCandidate(
            roomId: String,
            role: PeerRole,
            candidate: IceCandidateModel
        ): Result<Unit> = Result.success(Unit)

        override fun observeRoom(roomId: String): Flow<RoomSession?> =
            roomFlows.getOrPut(roomId) { MutableStateFlow(rooms[roomId]) }

        override fun observeRemoteCandidates(roomId: String, localRole: PeerRole): Flow<IceCandidateModel> =
            MutableSharedFlow()

        override suspend fun deleteRoomData(roomId: String): Result<Unit> {
            rooms.remove(roomId)
            return Result.success(Unit)
        }
    }
}
