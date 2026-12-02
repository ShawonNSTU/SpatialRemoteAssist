package com.spatialremoteassist.core.session

import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** One connected device, whatever the transport (Ktor on a server, Java-WebSocket inside the owner app). */
interface Peer {
    fun send(text: String)
    fun close(reason: String)
}

/**
 * One remote-assist session: the owner's phone, the owner's tablet and an expert.
 * The room keeps the shared [SessionState] so a device that joins late (or reconnects)
 * gets marks, the current repair step and the latest diagnosis straight away.
 */
class Room(val code: String, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Any()
    private val peers = LinkedHashMap<String, Peer>()
    var state = SessionState()
        private set

    val size: Int get() = synchronized(lock) { peers.size }

    fun join(e: Envelope, peer: Peer) = synchronized(lock) {
        val join = e.message as SessionMessage.Join
        val id = join.participant.id
        peers[id]?.takeIf { it !== peer }?.let { old -> runCatching { old.close("Replaced by a new connection") } }
        state = state.apply(e)
        peers[id] = peer
        peer.send(SessionCodec.encode(Envelope("relay", clock(), SessionMessage.Sync(state))))
        broadcastLocked(e, except = id)
    }

    fun relay(e: Envelope) = synchronized(lock) {
        if (e.message is SessionMessage.Join || e.message is SessionMessage.Sync) return
        // Guidance commands are stamped with the host's clock and echoed to the sender too, so
        // every device applies them in the same order (the sender doesn't apply them itself).
        val stamped = if (e.message is SessionMessage.Guide) e.copy(sentAtMs = clock()) else e
        state = state.apply(stamped)
        broadcastLocked(stamped, except = if (e.message is SessionMessage.Guide) "" else e.from)
    }

    /** Returns true when the room is now empty. */
    fun leave(participantId: String, peer: Peer): Boolean = synchronized(lock) {
        if (peers[participantId] !== peer) return peers.isEmpty()
        peers.remove(participantId)
        val e = Envelope(participantId, clock(), SessionMessage.Leave(participantId))
        state = state.apply(e)
        broadcastLocked(e, except = participantId)
        peers.isEmpty()
    }

    private fun broadcastLocked(e: Envelope, except: String) {
        val text = SessionCodec.encode(e)
        val to = (e.message as? SessionMessage.RtcSignal)?.to
        peers.filterKeys { it != except && (to == null || it == to) }.values.forEach { p -> runCatching { p.send(text) } }
    }
}

class RoomRegistry(private val random: Random = Random.Default) {
    private val rooms = ConcurrentHashMap<String, Room>()

    fun create(): Room {
        while (true) {
            val room = Room(random.nextInt(100_000, 1_000_000).toString())
            if (rooms.putIfAbsent(room.code, room) == null) return room
        }
    }

    fun get(code: String): Room? = rooms[code]
    fun getOrCreate(code: String): Room = rooms.computeIfAbsent(code) { Room(it) }
    fun remove(code: String) { rooms.remove(code) }

    companion object {
        val CODE = Regex("^[0-9]{6}$")
    }
}

/**
 * Handles one socket: the first message must be a join; after that every message is
 * stamped with the joined participant's id (clients cannot speak for someone else)
 * and relayed to the room.
 */
class RelayConnection(
    private val registry: RoomRegistry,
    private val code: String,
    private val peer: Peer,
    /** When false, only rooms created on this host can be joined. */
    private val createRoomsOnJoin: Boolean = true,
) {
    var participantId: String? = null
        private set
    private var room: Room? = null

    fun onText(text: String) {
        val e = runCatching { SessionCodec.decode(text) }.getOrNull() ?: return
        val me = participantId
        if (me == null) {
            val join = e.message as? SessionMessage.Join
            val r = when {
                join == null -> null
                createRoomsOnJoin -> registry.getOrCreate(code)
                else -> registry.get(code)
            }
            if (join == null) { peer.close(FIRST_MUST_JOIN); return }
            if (r == null) { peer.close(NO_SUCH_ROOM); return }
            participantId = join.participant.id
            room = r
            r.join(e.copy(from = join.participant.id), peer)
        } else {
            room?.relay(e.copy(from = me))
        }
    }

    fun onClose() {
        val me = participantId ?: return
        val r = room ?: return
        if (r.leave(me, peer) && createRoomsOnJoin) registry.remove(code)
    }

    companion object {
        const val FIRST_MUST_JOIN = "First message must be a join"
        const val NO_SUCH_ROOM = "No session with that code"
    }
}
