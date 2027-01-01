package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.party.LocalVideo
import com.lagradost.cloudstream4.desktop.party.Packet
import com.lagradost.cloudstream4.desktop.party.Phase
import com.lagradost.cloudstream4.desktop.party.RoomAsk
import com.lagradost.cloudstream4.desktop.party.RoomCipher
import com.lagradost.cloudstream4.desktop.party.RoomCode
import com.lagradost.cloudstream4.desktop.party.RoomLink
import com.lagradost.cloudstream4.desktop.party.RoomMedia
import com.lagradost.cloudstream4.desktop.party.RoomTitle
import com.lagradost.cloudstream4.desktop.party.WatchRoom
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rooms with several made-up devices, clocks that disagree and a slow network, in made-up time. */
class WatchRoomTest {
    private val film = RoomMedia(RoomTitle("Vibe", 2026))
    private fun episode(n: Int) = RoomMedia(RoomTitle("Show"), 1, n)

    /** Time, and a network that takes [delayMs] and hands everything to everyone else. */
    private class World(var delayMs: Long = 80) {
        var time = 0L
        val devices = mutableListOf<Device>()
        private class Mail(val at: Long, val to: Device, val packet: String)
        private val mail = mutableListOf<Mail>()
        val sent = mutableListOf<Packet>()

        fun post(from: Device, p: Packet): Boolean {
            if (!from.online) return false
            sent += p
            // Up to 2.3.3: it neither says nor reads anything of a queue
            fun Packet.old() = copy(playback = playback?.copy(queue = emptyList(), hasQueue = false))
            devices.filter { it !== from && it.online }.forEach { to ->
                if (to.old && p.ask?.action in RoomAsk.OF_QUEUE) return@forEach
                mail += Mail(time + delayMs, to, (if (from.old || to.old) p.old() else p).write())
            }
            return true
        }

        fun whoIsHere() = devices.filter { it.online }.let { on -> on.forEach { d -> d.room.here(on.associate { it.id to it.name }) } }

        fun run(ms: Long) {
            val end = time + ms
            while (time < end) {
                time += 50
                mail.filter { it.at <= time }.also { mail -= it.toSet() }.forEach { m -> if (m.to.online) Packet.read(m.packet)?.let { m.to.room.received(it) } }
                if (time % 250 == 0L) devices.forEach { it.tick() }
            }
        }

        fun device(name: String, starting: Boolean = false, clock: Long = 0) = Device(this, name, starting, clock).also { devices += it; it.come() }
        fun leader() = devices.filter { it.online && it.room.isLeader }
    }

    private class Device(val world: World, val name: String, starting: Boolean, val clock: Long) {
        val id = "%016x".format(name.hashCode().toLong() and 0xffffffffL)
        var online = false
        val room = WatchRoom(id, name, starting, { world.time + clock }) { world.post(this, it) }
        /** Does as the room says, this long after a video is chosen. Null: never. */
        var loadMs: Long? = 500
        var watches = true
        var held = false
        /** Has a version from before there was a queue. */
        var old = false
        private var media = 0
        private var chosenAt = 0L
        private var phase = Phase.Loading
        private var phaseAt = 0L
        var stall = false

        val state get() = room.state.value
        val playback get() = state.playback!!
        val lines get() = state.lines.map { "${it.name}: ${it.text}" }

        fun come() { online = true; room.connected(); world.whoIsHere() }
        fun drop() { online = false; room.lost(); world.whoIsHere() }

        fun tick() {
            val p = state.playback
            if (p != null && p.mediaId != media) { media = p.mediaId; chosenAt = world.time; phase = Phase.Loading; phaseAt = world.time }
            val loaded = loadMs?.let { world.time - chosenAt >= it } == true && !stall
            val before = phase
            phase = when {
                held -> Phase.Held
                loaded -> Phase.Ready
                phase == Phase.Loading && p != null && p.playing && id !in p.waiting && world.time - phaseAt > 3_000 -> Phase.Catching
                phase == Phase.Catching && p?.mediaId == media && world.time > chosenAt -> Phase.Catching
                else -> Phase.Loading
            }
            if (phase != before) phaseAt = world.time
            room.local = if (watches && p?.media != null) LocalVideo(media, phase, room.target(), 3_600_000) else null
            room.tick()
        }
    }

    private fun watching(vararg names: String, clocks: List<Long> = emptyList()): World {
        val w = World()
        names.forEachIndexed { i, n -> w.device(n, starting = i == 0, clock = clocks.getOrElse(i) { 0 }); w.run(1_000) }
        w.devices[0].room.ask(RoomAsk(RoomAsk.MEDIA, positionMs = 60_000, media = film))
        w.run(3_000)
        return w
    }

    private fun World.assertTogether(within: Long = 60) {
        val at = devices.filter { it.online }.map { it.room.target() }
        assertTrue(at.max() - at.min() <= within, "apart: $at")
    }

    // ---------- Codes and messages ----------

    @Test
    fun codesAreReadHoweverTheyAreTyped() {
        val code = RoomCode.create()
        assertEquals(9, code.length)
        assertEquals(code, RoomCode.read(RoomCode.show(code)))
        assertEquals(code, RoomCode.read(" " + RoomCode.show(code).lowercase().replace('-', ' ')))
        assertNull(RoomCode.read("hello"))
        assertNull(RoomCode.read("A-K7QM-4XP0"), "0 isn't in codes")
        assertTrue(RoomCode.isKnownServer(code))
        assertFalse(RoomCode.isKnownServer("B" + code.drop(1)))
        assertEquals(200, (1..200).map { RoomCode.create() }.toSet().size)
    }

    @Test
    fun onlyTheCodeOpensTheMessages() {
        val mine = RoomCipher("AK7QM4XPD")
        val sealed = mine.seal("hello")
        assertEquals("hello", RoomCipher("AK7QM4XPD").open(sealed))
        assertNull(RoomCipher("AK7QM4XPE").open(sealed))
        assertNotEquals(sealed, mine.seal("hello"), "the same words never look the same")
        assertFalse("K7QM" in mine.topic || "hello" in sealed)
        assertNotEquals(mine.topic, RoomCipher("AK7QM4XPE").topic)
        assertNull(mine.open(sealed.dropLast(6) + "AAAAA="))
        assertNull(mine.open("not base64!"))
        assertNull(mine.open("A".repeat(20_000)))
        assertNull(mine.open(""))
    }

    @Test
    fun nonsenseFromOthersIsDropped() {
        val id = "0123456789abcdef"
        fun read(json: String) = Packet.read(json)
        assertNull(read("[1,2"))
        assertNull(read("""{"kind":"chat","from":"me","text":"hi"}"""))
        assertNull(read("""{"kind":"chat","from":"$id","text":"  \n "}"""))
        assertNull(read("""{"kind":"react","from":"$id","text":"<script>"}"""))
        assertNull(read("""{"kind":"ask","from":"$id","ask":{"action":"format"}}"""))
        assertNull(read("""{"kind":"ask","from":"$id","ask":{"action":"rate","rate":"NaN"}}"""))
        assertEquals(3f, read("""{"kind":"ask","from":"$id","ask":{"action":"rate","rate":90}}""")!!.ask!!.rate)
        assertEquals(0, read("""{"kind":"ask","from":"$id","ask":{"action":"seek","positionMs":-5}}""")!!.ask!!.positionMs)
        assertEquals("a b c", read("""{"kind":"chat","from":"$id","text":"a\nb\u202e\u0007c"}""")!!.text)
        assertEquals(Packet.MAX_CHAT, read("""{"kind":"chat","from":"$id","text":"${"x".repeat(5_000)}"}""")!!.text!!.length)
        val media = read("""{"kind":"ask","from":"$id","ask":{"action":"media","media":{"title":{"name":"A","imdb":"x","url":"file:///etc/passwd"},"episode":-4}}}""")!!.ask!!.media!!
        assertNull(media.title.url); assertNull(media.title.imdb); assertNull(media.episode)
        // Kept whole: an emoji of several parts, and one at the very end of what fits
        assertEquals("👨‍👩‍👧 hi", Packet.plain("👨‍👩‍👧 hi", 50))
        assertEquals("abc", Packet.plain("abc😀", 4))
    }

    @Test
    fun aVideosLinkIsNeverInAMessage() {
        val w = watching("Ann", "Bob")
        val fields = w.sent.joinToString { it.write() }
        assertFalse("http" in fields, fields.take(500))
    }

    // ---------- Together ----------

    @Test
    fun everyoneIsAtTheSamePlaceWhateverTheirClocks() {
        val w = watching("Ann", "Bob", "Cat", clocks = listOf(0, 86_400_000, -5_000_000))
        w.run(20_000)
        w.assertTogether()
        assertTrue(w.devices.all { it.playback.running })
        assertEquals(1, w.leader().size)
        // It moved as much as time did, less what the loading took
        assertTrue(abs(w.devices[1].room.target() - (60_000 + 22_500)) < 1_500, "${w.devices[1].room.target()}")
    }

    @Test
    fun anyoneCanPauseAndSkipAndTheOthersHearWho() {
        val w = watching("Ann", "Bob", "Cat")
        val (a, b, c) = w.devices
        assertTrue(b.room.ask(RoomAsk(RoomAsk.PAUSE)))
        w.run(400)
        assertTrue(w.devices.none { it.playback.playing })
        assertTrue("Bob: paused" in a.lines && "Bob: paused" in c.lines && "Bob: paused" !in b.lines)
        val stopped = a.room.target()
        w.run(5_000)
        assertEquals(stopped, c.room.target())
        c.room.ask(RoomAsk(RoomAsk.SEEK, positionMs = 750_000))
        c.room.ask(RoomAsk(RoomAsk.PLAY))
        w.run(400)
        assertTrue(a.room.target() in 750_000..750_500)
        w.assertTogether()
        assertTrue("Cat: went to 12:30" in b.lines)
        b.room.ask(RoomAsk(RoomAsk.RATE, rate = 1.5f))
        w.run(10_400)
        assertTrue(a.room.target() > 750_000 + 15_000)
        w.assertTogether(100)
    }

    @Test
    fun twoPeoplePressingAtOnceEndUpAgreeing() {
        val w = watching("Ann", "Bob", "Cat")
        val (a, b, c) = w.devices
        b.room.ask(RoomAsk(RoomAsk.SEEK, positionMs = 100_000))
        c.room.ask(RoomAsk(RoomAsk.SEEK, positionMs = 900_000))
        a.room.ask(RoomAsk(RoomAsk.PAUSE))
        w.run(1_000)
        assertEquals(1, w.devices.map { it.playback.positionMs to it.playback.playing }.toSet().size)
        assertFalse(b.playback.playing)
        w.assertTogether(0)
        // Both press pause: it stays paused
        b.room.ask(RoomAsk(RoomAsk.PLAY)); w.run(500)
        b.room.ask(RoomAsk(RoomAsk.PAUSE)); c.room.ask(RoomAsk(RoomAsk.PAUSE))
        w.run(500)
        assertTrue(w.devices.none { it.playback.playing })
    }

    @Test
    fun theHostCanKeepTheControls() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        assertFalse(b.room.ask(RoomAsk(RoomAsk.HOST_ONLY, on = true)), "only the host decides that")
        a.room.ask(RoomAsk(RoomAsk.HOST_ONLY, on = true))
        w.run(300)
        assertFalse(b.state.mayControl)
        assertFalse(b.room.ask(RoomAsk(RoomAsk.PAUSE)))
        // An app that doesn't ask itself first
        w.post(b, Packet(Packet.ASK, b.id, ask = RoomAsk(RoomAsk.PAUSE)))
        w.run(300)
        assertTrue(a.playback.playing)
        a.room.ask(RoomAsk(RoomAsk.PAUSE))
        w.run(300)
        assertFalse(b.playback.playing)
    }

    @Test
    fun theQueuePlaysInOrderWhoeverAddedIt() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        fun media(name: String) = RoomMedia(RoomTitle(name))
        a.room.ask(RoomAsk(RoomAsk.HOST_ONLY, on = true)); w.run(300)
        // Anyone can suggest something, though only the host has the controls
        assertTrue(b.room.ask(RoomAsk(RoomAsk.QUEUE, media = media("One")))); w.run(300)
        assertTrue(a.room.ask(RoomAsk(RoomAsk.QUEUE, media = media("Two")))); w.run(300)
        assertTrue(b.room.ask(RoomAsk(RoomAsk.QUEUE, media = media("Three")))); w.run(300)
        listOf(a, b).forEach { d -> assertEquals(listOf("One", "Two", "Three"), d.playback.queue.map { it.media.title.name }) }
        assertTrue("Bob: added One to the queue" in a.lines, "${a.lines}")
        assertEquals("One is in the queue already.", b.room.queueProblem(media("One")))
        assertEquals("Bob" to 1, b.name to b.playback.mediaId, "nothing else changed")

        // Bob takes back his own, not Ann's
        val (one, two, three) = b.playback.queue
        assertFalse(b.room.ask(RoomAsk(RoomAsk.UNQUEUE, queued = two.id)))
        assertFalse(b.room.ask(RoomAsk(RoomAsk.PLAY_QUEUED, queued = one.id)))
        assertTrue(b.room.ask(RoomAsk(RoomAsk.UNQUEUE, queued = three.id))); w.run(300)
        assertEquals(2, a.playback.queue.size)

        // The video ends: only the one who keeps time goes on
        assertFalse(b.room.playQueue())
        assertTrue(a.room.playQueue()); w.run(3_000)
        listOf(a, b).forEach { d -> assertEquals("One" to listOf("Two"), d.playback.media!!.title.name to d.playback.queue.map { it.media.title.name }) }
        assertTrue(b.playback.running)
        a.room.ask(RoomAsk(RoomAsk.PLAY_QUEUED, queued = two.id)); w.run(300)
        assertEquals("Two", b.playback.media!!.title.name)
        assertFalse(a.room.playQueue(), "it's empty now")
    }

    @Test
    fun whoeverHasTheControlsReordersTheQueue() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        for (name in listOf("One", "Two", "Three")) { a.room.ask(RoomAsk(RoomAsk.QUEUE, media = RoomMedia(RoomTitle(name)))); w.run(300) }
        fun id(name: String) = a.playback.queue.first { it.media.title.name == name }.id
        fun move(by: Device, name: String, place: Int) = by.room.ask(RoomAsk(RoomAsk.MOVE_QUEUED, queued = id(name), place = place)).also { w.run(300) }
        fun order(vararg names: String) = listOf(a, b).forEach { d -> assertEquals(names.toList(), d.playback.queue.map { it.media.title.name }, d.name) }

        assertTrue(move(b, "Three", 0)); order("Three", "One", "Two")
        assertTrue(move(a, "Three", 1)); order("One", "Three", "Two")
        // Past either end it stops there
        move(b, "One", 99); order("Three", "Two", "One")
        move(b, "Three", -1); order("Three", "Two", "One")
        assertEquals(1, b.playback.mediaId, "the video goes on")

        a.room.ask(RoomAsk(RoomAsk.HOST_ONLY, on = true)); w.run(300)
        assertFalse(move(b, "One", 0)); order("Three", "Two", "One")
        assertTrue(a.room.playQueue()); w.run(3_000)
        assertEquals("Three", b.playback.media!!.title.name)
    }

    @Test
    fun theQueueWaitsWhileAnOlderVersionKeepsTime() {
        val w = watching("Ann", "Old", "Cat")
        val (ann, old, cat) = w.devices
        old.old = true
        fun media(name: String) = RoomMedia(RoomTitle(name))
        fun Device.queued() = playback.queue.map { it.media.title.name }
        assertTrue(cat.room.ask(RoomAsk(RoomAsk.QUEUE, media = media("One")))); w.run(300)
        assertNull(cat.room.queuePaused())
        assertEquals(listOf("One"), cat.queued())

        // Ann goes: the next in line has the older version
        ann.drop(); w.run(20_000)
        assertEquals(listOf(old), w.leader())
        assertEquals(listOf("One"), cat.queued(), "it isn't forgotten")
        assertTrue("Old has an older version" in cat.room.queuePaused().orEmpty(), "${cat.room.queuePaused()}")
        assertEquals(cat.room.queuePaused(), cat.room.queueProblem(media("Two")))
        assertFalse(cat.room.ask(RoomAsk(RoomAsk.QUEUE, media = media("Two"))), "not said to be added when it isn't")
        // All else works
        assertTrue(cat.room.ask(RoomAsk(RoomAsk.PAUSE))); w.run(300)
        assertFalse(old.playback.playing)

        old.drop(); w.run(20_000)
        assertEquals(listOf(cat), w.leader())
        assertNull(cat.room.queuePaused())
        assertEquals(listOf("One"), cat.queued(), "and goes on")
        assertTrue(cat.room.playQueue())
    }

    @Test
    fun aFullQueueStillFitsInAMessage() {
        val w = watching("Ann", "Bob")
        val a = w.devices[0]
        val cipher = RoomCipher("AK7QM4XPD")
        var added = 0
        while (a.room.queueProblem(RoomMedia(RoomTitle("Film $added", url = "https://a.invalid/" + "x".repeat(900)))) == null) {
            a.room.ask(RoomAsk(RoomAsk.QUEUE, media = RoomMedia(RoomTitle("Film $added", url = "https://a.invalid/" + "x".repeat(900))))); added++
        }
        w.run(300)
        assertTrue(added in 5..Packet.MAX_QUEUE, "$added")
        assertEquals(added, w.devices[1].playback.queue.size)
        assertNotNull(cipher.open(cipher.seal(w.sent.last { it.kind == Packet.PLAYBACK }.write())))
    }

    // ---------- Loading ----------

    @Test
    fun theOthersWaitForASlowOneButNotForever() {
        val w = watching("Ann", "Bob", "Cat")
        val (a, b, c) = w.devices
        c.loadMs = 8_000
        a.room.ask(RoomAsk(RoomAsk.MEDIA, media = episode(2)))
        w.run(4_000)
        assertEquals(listOf(c.id), a.playback.waiting)
        assertEquals(0, b.room.target())
        w.run(5_000)
        assertTrue(b.playback.running, "Cat is there")
        assertTrue(b.room.target() in 100..2_000)
        c.loadMs = null
        b.room.ask(RoomAsk(RoomAsk.MEDIA, media = episode(3)))
        w.run(15_000)
        assertEquals(0, a.room.target())
        w.run(12_000)
        assertTrue(a.playback.running && a.room.target() in 3_000..8_000, "${a.playback} ${a.room.target()}")
        // It comes later, and nobody stops for it again
        c.loadMs = 28_000
        val before = a.room.target()
        w.run(10_000)
        assertTrue(a.room.target() - before > 9_500)
        assertEquals(Phase.Ready, a.state.members.first { it.name == "Cat" }.phase)
    }

    @Test
    fun aVideoThatRunsDryStopsTheOthersForAMoment() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        w.run(5_000)
        b.stall = true
        w.run(1_000)
        assertFalse(a.playback.running)
        assertTrue(a.playback.playing)
        b.stall = false
        w.run(1_000)
        assertTrue(a.playback.running)
        w.assertTogether()
    }

    @Test
    fun aHostWhoseVideoWontLoadHandsOverTheTime() {
        val w = watching("Ann", "Bob", "Cat")
        val (a, b) = w.devices
        a.loadMs = null
        b.room.ask(RoomAsk(RoomAsk.MEDIA, media = episode(2)))
        w.run(30_000)
        assertEquals(listOf(b), w.leader())
        assertTrue(b.playback.running)
        assertEquals(a.id, b.playback.owner, "still the host")
    }

    @Test
    fun aPhoneCallPausesOnlyThatPhone() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        a.held = true
        w.run(3_000)
        assertEquals(listOf(b), w.leader())
        assertTrue(b.playback.running)
        a.held = false
        w.run(3_000)
        w.assertTogether()
        assertEquals(1, w.leader().size)
    }

    @Test
    fun itStopsWhereItWasWhenEveryoneClosesTheVideo() {
        val w = watching("Ann", "Bob")
        w.run(20_000)
        w.devices.forEach { it.watches = false }
        w.run(1_000)
        val at = w.devices[0].room.target()
        assertFalse(w.devices[0].playback.playing)
        w.run(60_000)
        assertEquals(at, w.devices[1].room.target())
    }

    // ---------- Coming and going ----------

    @Test
    fun someoneLateIsWhereTheOthersAre() {
        val w = watching("Ann", "Bob")
        w.run(30_000)
        val dan = w.device("Dan", clock = 777_000)
        w.run(3_000)
        assertEquals(film, dan.playback.media)
        w.assertTogether()
        assertTrue(w.devices[0].playback.running)
        assertTrue("Dan: joined" in w.devices[0].lines && "Dan: joined" in w.devices[1].lines)
        assertTrue(dan.lines.none { "joined" in it })
        assertEquals(listOf("Ann", "Bob", "Dan"), dan.state.members.map { it.name })
    }

    @Test
    fun theOneWhoCameNextKeepsTimeWhenTheHostLeaves() {
        val w = watching("Ann", "Bob", "Cat", clocks = listOf(0, 9_999_999, -400_000))
        w.run(10_000)
        val at = w.devices[1].room.target()
        w.devices[0].drop()
        w.run(4_500)
        assertEquals(listOf(w.devices[1]), w.leader())
        w.run(500)
        w.assertTogether()
        assertTrue(abs(w.devices[2].room.target() - (at + 5_000)) < 300, "nothing was skipped")
        w.run(3_000)
        assertTrue("Ann: left" in w.devices[2].lines)
        w.run(30_000)
        assertEquals(w.devices[1].id, w.devices[2].playback.owner)
        assertTrue(w.devices[2].room.ask(RoomAsk(RoomAsk.PAUSE)))
        w.run(300)
        assertFalse(w.devices[1].playback.playing)
    }

    @Test
    fun twoAtOnceTakingOverSettleOnOne() {
        val w = watching("Ann", "Bob", "Cat", "Dan")
        w.devices[0].drop(); w.devices[1].drop()
        w.run(20_000)
        assertEquals(1, w.leader().size)
        w.assertTogether()
        w.devices[1].come(); w.devices[0].come()
        w.run(8_000)
        assertEquals(1, w.leader().size, "the ones who come back don't take it again")
        assertEquals(1, w.devices.map { it.playback.term to it.state.leader }.toSet().size)
        w.assertTogether()
    }

    @Test
    fun aShortDropChangesNothing() {
        val w = watching("Ann", "Bob")
        w.run(3_000)
        w.devices[0].drop()
        w.run(1_500)
        w.devices[0].come()
        w.run(8_000)
        assertEquals(listOf(w.devices[0]), w.leader())
        assertTrue(w.devices[1].lines.none { "left" in it || "joined" in it }, "${w.devices[1].lines}")
        w.assertTogether()
    }

    @Test
    fun whileDisconnectedTheVideoGoesOnAndNothingIsLost() {
        val w = watching("Ann", "Bob")
        val (a, b) = w.devices
        b.drop()
        val at = b.room.target()
        w.run(5_000)
        assertEquals(RoomLink.Lost, b.state.link)
        assertTrue(abs(b.room.target() - at - 5_000) < 100)
        assertFalse(b.room.ask(RoomAsk(RoomAsk.PAUSE)))
        a.room.ask(RoomAsk(RoomAsk.SEEK, positionMs = 10_000))
        w.run(1_000)
        b.come()
        w.run(1_000)
        w.assertTogether()
    }

    @Test
    fun aWrongCodeSaysSo() {
        val w = World()
        val lost = w.device("Lost")
        w.run(7_000)
        assertEquals(RoomLink.Closed, lost.state.link)
        assertNotNull(lost.state.closedBecause)
    }

    @Test
    fun theEleventhPersonIsToldItsFull() {
        val w = watching(*(1..10).map { "P$it" }.toTypedArray())
        val more = w.device("More")
        w.run(2_000)
        assertEquals("This room is full.", more.state.closedBecause)
        assertTrue(w.devices.take(10).all { it.state.link == RoomLink.Open })
    }

    // ---------- Talking ----------

    @Test
    fun chatReachesEveryoneExceptWhoMutedThem() {
        val w = watching("Ann", "Bob", "Cat")
        val (a, b, c) = w.devices
        c.room.mute(b.id, true)
        assertTrue(b.room.chat("  hello\nthere "))
        w.run(200)
        assertTrue("Bob: hello there" in a.lines && "Bob: hello there" in b.lines && "Bob: hello there" !in c.lines)
        assertFalse(b.room.chat("   "))
        // A flood is cut short
        repeat(100) { w.post(b, Packet(Packet.CHAT, b.id, text = "spam $it")) }
        w.run(300)
        assertTrue(a.lines.count { "spam" in it } <= 12)
        assertTrue(a.playback.running)
    }

    @Test
    fun twoWithTheSameNameCanBeToldApart() {
        val w = World()
        w.device("Sam", starting = true)
        w.device("sam")
        w.run(500)
        assertEquals(listOf("Sam", "sam 2"), w.devices[0].state.members.map { it.name })
    }

    @Test
    fun anHourTakesFewMessages() {
        val w = watching("Ann", "Bob", "Cat")
        w.sent.clear()
        w.run(3_600_000)
        assertTrue(w.sent.size < 700, "${w.sent.size} an hour")
        w.assertTogether()
    }
}
