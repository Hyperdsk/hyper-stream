package com.lagradost.cloudstream4.desktop

import com.lagradost.cloudstream4.desktop.meta.Catalog
import com.lagradost.cloudstream4.desktop.meta.CatalogTitle
import com.lagradost.cloudstream4.desktop.meta.ContentGuide
import com.lagradost.cloudstream4.desktop.meta.Mood
import com.lagradost.cloudstream4.desktop.meta.People
import com.lagradost.cloudstream4.desktop.player.Chapter
import com.lagradost.cloudstream4.desktop.player.SkipStamp
import com.lagradost.cloudstream4.desktop.player.SkipType
import com.lagradost.cloudstream4.desktop.player.VideoSkipStamp
import com.lagradost.cloudstream4.desktop.player.chapterMarks
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoodAndContentTest {
    private fun title(name: String, vararg genres: String) = CatalogTitle("tt$name", name, 2020, false, null, null, null, genres.toList())

    @Test
    fun aMoodReadsOnUntilEnoughFit() = runBlocking {
        val funny = Mood.all.first { it.id == "funny" }
        assertTrue(funny.fits(listOf("Comedy", "Romance")))
        assertTrue(!funny.fits(listOf("Comedy", "Horror")))
        assertTrue(Mood.all.first { it.id == "puzzling" }.fits(listOf("Thriller")), "the listing says it's a mystery")
        val asked = mutableListOf<Int>()
        // One in ten fits: it stops after a few pages all the same, and says how far it got
        val page = funny.collect(100) { from -> asked += from; Catalog.Page((0 until 50).map { if (it % 10 == 0) title("${from + it}", "Comedy") else title("${from + it}", "Comedy", "Crime") }, 50) }
        assertEquals(listOf(100, 150, 200, 250), asked)
        assertEquals(20 to 200, page.titles.size to page.read)
        assertEquals(0, funny.collect(0) { Catalog.Page(emptyList(), 0) }.read, "the end")
        assertEquals(Mood.all.size, Mood.all.map { it.name }.distinct().size)
    }

    @Test
    fun warningsAreReadFromWholeWords() {
        assertEquals(listOf("Violence", "Blood and gore"), ContentGuide.topics(listOf("Bloody violence")))
        assertEquals(emptyList(), ContentGuide.topics(listOf("nonviolence", "non-violence", "sextet", "drugstore")))
        assertEquals(listOf("Sexual violence", "Suicide and self-harm"), ContentGuide.topics(listOf("rape", "suicide attempt")))
        fun wikidata(row: String) = ContentGuide.parseWikidata("""{"results":{"bindings":[$row]}}""")
        assertEquals("PG-13 (US)", wikidata("""{"mpaLabel":{"value":"PG-13"},"bbfcLabel":{"value":"12A certificate"}}""")?.rating)
        assertEquals("15 (UK)", wikidata("""{"bbfcLabel":{"value":"15 certificate"}}""")?.rating)
        // No English name for it
        assertNull(wikidata("""{"mpaLabel":{"value":"Q23649984"}}"""))
        assertNull(wikidata(""))
    }

    @Test
    fun anActorsPictureIsOnlyTheirs() {
        fun picture(name: String, vararg people: String) = com.lagradost.cloudstream4.desktop.meta.Imdb.pictureOf(
            name, com.lagradost.cloudstream4.desktop.data.jsonMapper.readTree("""{"d":[${people.joinToString()}]}"""),
        )
        fun entry(id: String, name: String, picture: Boolean = true) = """{"id":"$id","l":"$name"${if (picture) ""","i":{"imageUrl":"https://m.media-amazon.com/images/M/$id._V1_.jpg"}""" else ""}}"""
        assertEquals("https://m.media-amazon.com/images/M/nm2._V1_UX240_.jpg", picture("Riddhi Dogra", entry("tt1", "Riddhi Dogra"), entry("nm2", "Ridhi Dogra")))
        assertNull(picture("Eijaz Khan", entry("nm1", "Ejaz Khan Junior")))
        // IMDb leaves out some of the accents
        listOf("Serkan Çayoğlu" to "Serkan Çayoglu", "Mert Yazıcıoğlu" to "Mert Yazicioglu", "İsmail Ege Şaşmaz" to "Ismail Ege Sasmaz").forEach { (name, listed) ->
            assertEquals("https://m.media-amazon.com/images/M/nm1._V1_UX240_.jpg", picture(name, entry("nm1", listed)), name)
        }
        // The best known one has none: not the picture of a namesake
        assertNull(picture("Sunil Grover", entry("nm1", "Sunil Grover", picture = false), entry("nm2", "Sunil Grover")))
    }

    @Test
    fun showsAndSeasonsToCome() {
        val today = java.time.LocalDate.of(2026, 12, 31)
        fun episode(name: String, id: String?, season: Int, number: Int, day: String, weight: Int = 90, type: String = "Scripted", premiered: String = "2018-10-16") =
            """{"season":$season,"number":$number,"airdate":"$day","_embedded":{"show":{"name":"$name","type":"$type","weight":$weight,"premiered":"$premiered","genres":["Drama","Science-Fiction"],
                "rating":{"average":8.1},"externals":{"imdb":${id?.let { "\"$it\"" }}},"image":{"original":"https://static.tvmaze.com/x.jpg"},"summary":"<p>A <b>show</b>.</p>"}}}"""
        val answer = listOf(
            episode("The Rookie", "tt7587890", 10, 1, "2028-01-06"), episode("The Rookie", "tt7587890", 9, 1, "2027-01-06"), episode("The Rookie", "tt7587890", 9, 2, "2027-01-13"),
            episode("Neuromancer", "tt31512174", 1, 1, "2027-01-22", weight = 100, premiered = "2027-01-22"), episode("Out today", "tt0000005", 1, 1, "2026-12-31"),
            episode("Tonight", "tt0000006", 2027, 1, "2027-01-04", type = "Talk Show"), episode("Yearly", "tt0000007", 2027, 1, "2027-01-04"), episode("Nobody knows it", null, 1, 1, "2027-02-01"),
        ).joinToString(",", "[", "]")
        val (neuromancer, rookie) = com.lagradost.cloudstream4.desktop.meta.UpcomingShows.read(answer.byteInputStream(), today).also { assertEquals(2, it.size, "$it") }
        assertEquals("22 Jan 2027" to 2027, neuromancer.coming(today) to neuromancer.year)
        assertEquals("Season 9 · 6 Jan 2027" to 2018, rookie.coming(today) to rookie.year)
        assertEquals(listOf("A show.", "8.1", listOf("Drama", "Sci-Fi")), listOf(rookie.plot, rookie.rating, rookie.genres))
        assertNull(rookie.coming(java.time.LocalDate.of(2027, 1, 6)))
    }

    @Test
    fun theCrewComesAfterTheCast() {
        fun person(name: String, role: String? = null) = com.lagradost.cloudstream4.desktop.meta.ImdbPerson("name:$name", name, null, role)
        val info = com.lagradost.cloudstream4.desktop.data.jsonMapper.readValue(
            """{"id":"tt1","title":"A Film"}""", com.lagradost.cloudstream4.desktop.meta.ImdbInfo::class.java,
        ).copy(stars = listOf(person("Ann", "The Captain")), directors = listOf(person("Bob")), writers = listOf(person("Bob"), person("Cy")))
        assertEquals(listOf("Ann" to "The Captain", "Bob" to "Director, Writer", "Cy" to "Writer"), com.lagradost.cloudstream4.desktop.ui.castAndCrew(emptyList(), info).map { it.actor.name to it.roleString })
        assertTrue(com.lagradost.cloudstream4.desktop.ui.castAndCrew(emptyList(), null).isEmpty())
    }

    @Test
    fun actorsAreFoundByWhatWasTyped() {
        fun entry(id: String, name: String, known: String, picture: Boolean = true) = """{"id":"$id","l":"$name","s":"$known"${if (picture) ""","i":{"imageUrl":"https://m.media-amazon.com/images/M/$id._V1_.jpg"}""" else ""}}"""
        val answer = com.lagradost.cloudstream4.desktop.data.jsonMapper.readTree(
            """{"d":[${listOf(
                entry("nm1", "Josh Brolin", "Actor, Avengers: Endgame (2019)"), entry("tt1", "Searching for Josh Brolin", "Julie Phillips"),
                entry("nm2", "Colin Jost", "Actor, Saturday Night Live"), entry("nm3", "Josh Brolin", "Actor, Something", picture = false),
                entry("nm4", "Josh Bolin", "Visual Effects, A Film"), entry("nm5", "Dulquer Salmaan", "Actor, Sita Ramam (2022)"),
            ).joinToString()}]}""",
        )
        fun found(query: String) = com.lagradost.cloudstream4.desktop.meta.Imdb.actorsIn(query, answer).map { it.id }
        assertEquals(listOf("nm1"), found("josh brolin"))
        assertEquals(listOf("nm1"), found("brol JOSH"))
        assertEquals(listOf("nm5"), found("salman"))
        assertEquals(emptyList(), found("dune"))
    }

    @Test
    fun filmsToComeAreInTheOrderTheyComeOut() {
        val today = java.time.LocalDate.of(2026, 12, 31)
        fun row(id: String, name: String, day: String) = """{"imdb":{"value":"$id"},"name":{"value":"$name"},"day":{"value":"${day}T00:00:00Z"}}"""
        val page = com.lagradost.cloudstream4.desktop.meta.Upcoming.parse(
            com.lagradost.cloudstream4.desktop.data.jsonMapper.readTree(
                """{"results":{"bindings":[${row("tt0000002", "Later", "2027-11-24")},${row("tt0000001", "Soon", "2027-01-14")},${row("tt0000003", "Out", "2026-12-31")},${row("nm1", "A person", "2027-02-01")}]}}""",
            ), today,
        )
        assertEquals(listOf("Soon", "Later"), page.titles.map { it.name })
        val soon = page.titles.first()
        assertEquals("14 Jan 2027", soon.comingOn(today))
        // A list saved a while ago: it's out by now, or never had a date that can be read
        assertNull(soon.comingOn(java.time.LocalDate.of(2027, 1, 14)))
        assertNull(soon.copy(releases = "soon").comingOn(today))
    }

    @Test
    fun namesInOtherScriptsKeepListsOfTheirOwn() {
        assertNotEquals(People.list("شاہ رخ خان", false).id, People.list("عامر خان خا", false).id)
        assertEquals(People.list("Shah Rukh Khan", false).id, People.list(" shah rukh khan", false).id)
    }

    @Test
    fun marksComeFromTheFileOrTheSkipTimes() {
        fun stamp(type: SkipType, from: Long, to: Long) = VideoSkipStamp(SkipStamp(type, from, to), false, "test")
        val own = listOf(Chapter(0, "A"), Chapter(50_000, "B"), Chapter(999_000, "past the end"))
        val skips = listOf(stamp(SkipType.Credits, 550_000, 600_000), stamp(SkipType.Intro, 60_000, 90_000))
        assertEquals(listOf("A", "B"), chapterMarks(own, skips, 600_000).map { it.title })
        // One chapter tells nothing apart
        assertEquals(
            listOf(Chapter(0, "Beginning"), Chapter(60_000, "Intro"), Chapter(90_000, "After the intro"), Chapter(550_000, "Credits")),
            chapterMarks(own.take(1), skips, 600_000),
        )
        assertEquals(emptyList(), chapterMarks(own, skips, 0))
        assertEquals(emptyList(), chapterMarks(emptyList(), emptyList(), 600_000))
    }
}
