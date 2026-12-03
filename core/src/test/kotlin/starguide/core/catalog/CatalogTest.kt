package starguide.core.catalog

import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CatalogTest {
    private val catalog = Catalog.default

    @Test
    fun loadsQuickly() {
        val ms = measureTimeMillis { Catalog.load() }
        assertTrue(ms < 1500, "загрузка $ms мс")
    }

    @Test
    fun stars() {
        assertTrue(catalog.stars.size >= 5000)
        assertTrue(catalog.stars.all { it.mag <= 6.5 })
        val vega = assertNotNull(catalog.star(91262))
        assertEquals("Вега", vega.nameRu)
        assertEquals("α Lyr", vega.designation)
        assertEquals(279.23, vega.raDeg, 0.05)
    }

    @Test
    fun constellations() {
        assertEquals(88, catalog.constellations.size)
        assertEquals(88, catalog.constellations.map { it.abbr }.toSet().size)
        assertTrue(catalog.constellations.all { it.nameRu.isNotBlank() && it.lines.isNotEmpty() })
        for (c in catalog.constellations) for (line in c.lines) for (hip in line) {
            assertNotNull(catalog.star(hip), "${c.abbr}: нет звезды HIP $hip")
        }
        assertEquals("Орион", catalog.constellation("Ori")!!.nameRu)
        assertNotNull(catalog.constellation("CON:Ser"))
    }

    @Test
    fun dsos() {
        assertEquals(110, catalog.dsos.count { it.messier != null })
        assertEquals(catalog.dsos.size, catalog.dsos.map { it.id }.toSet().size)
        assertTrue(catalog.dso("M31")!!.nameRu.contains("Андромед"))
        assertEquals("M31", catalog.dso("NGC 224")!!.id)
        assertEquals("M31", catalog.dso("m 31")!!.id)
        assertNotNull(catalog.dso("GC"))
        assertTrue(catalog.dsos.all { it.raDeg in 0.0..360.0 && it.decDeg in -90.0..90.0 })
    }

    @Test
    fun search() {
        assertEquals("M31", catalog.search("андромеды").first().id)
        assertEquals("M42", catalog.search("m 42").first().id)
        assertEquals("M42", catalog.search("M42").first().id)
        assertEquals("HIP:91262", catalog.search("Вега").first().id)
        val orion = catalog.search("ориона").map { it.id }
        assertTrue("CON:Ori" in orion && "M42" in orion, "$orion")
        assertEquals("BODY:JUPITER", catalog.search("юпитер").first().id)
        assertEquals("M45", catalog.search("плеяды").first().id)
        assertTrue(catalog.search("").isEmpty())
        assertTrue(catalog.search("ЁЖИКВТУМАНЕ").isEmpty())
        // «M1» не должен выдавать M10–M19 раньше M1
        assertEquals("M1", catalog.search("M1").first().id)
        assertTrue(catalog.search("M1").none { it.id == "M110" })
    }

    @Test
    fun localizedNames() {
        val ori = catalog.constellation("Ori")!!
        assertEquals("Orion", starguide.core.i18n.L10n.with(starguide.core.i18n.Lang.EN) { ori.name })
        assertEquals("Орион", starguide.core.i18n.L10n.with(starguide.core.i18n.Lang.RU) { ori.name })
        assertEquals("Vega", starguide.core.i18n.L10n.with(starguide.core.i18n.Lang.EN) { catalog.star(91262)!!.displayName })
        assertEquals("Mars", starguide.core.i18n.L10n.with(starguide.core.i18n.Lang.EN) { catalog.hit("BODY:MARS")!!.title })
        assertEquals("Місяць", starguide.core.i18n.L10n.with(starguide.core.i18n.Lang.UK) { starguide.core.sky.Body.MOON.displayName })
        assertEquals(starguide.core.i18n.Lang.UK, starguide.core.i18n.Lang.fromTag("uk-UA"))
        assertEquals(starguide.core.i18n.Lang.EN, starguide.core.i18n.Lang.fromTag("de"))
        assertEquals("BODY:MARS", catalog.search("mars").first().id)
    }

    @Test
    fun hitById() {
        assertEquals("Орион", catalog.hit("CON:Ori")!!.title)
        assertEquals("Марс", catalog.hit("BODY:MARS")!!.title)
        assertEquals("Вега", catalog.hit("HIP:91262")!!.title)
        assertEquals(null, catalog.hit("CON:Xyz"))
    }
}
