package starguide.core.catalog

import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun cyrillicDesignationsAndBareNumbers() {
        assertEquals("M31", catalog.search("НГК 224").first().id)
        assertEquals("M31", catalog.search("Н224").first().id)
        assertEquals("IC434", catalog.search("ІС 434").first().id, "украинская І и кириллическая С")
        assertEquals("HIP:91262", catalog.search("НІР 91262").first().id, "кириллические Н, І, Р")
        assertEquals("M1", catalog.search("м1").first().id)
        assertTrue(catalog.search("м1").none { it.id == "M110" })
        // номер не разрывается: «224» не находит NGC 2240/1224, «m3» — M31
        assertTrue(catalog.search("m3").none { it.id == "M31" })
        assertTrue(catalog.search("1976", 10).any { it.id == "M42" }, "NGC 1976 = M42")
        // русские слова не превращаются в обозначения
        assertEquals("M31", catalog.search("андромеды").first().id)
        assertEquals("HIP:91262", catalog.search("вега").first().id)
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
    fun contentComplete() {
        val placeholder = Regex("^M\\d+ — ")
        val messier = catalog.dsos.filter { it.messier != null }
        assertEquals(110, messier.size)
        for (d in messier) {
            assertTrue(!placeholder.containsMatchIn(d.nameRu), "${d.id}: заглушка вместо названия «${d.nameRu}»")
            assertTrue(d.descriptionRu.isNotBlank(), "${d.id}: нет описания")
        }
        assertTrue(catalog.dsos.size >= 145, "DSO всего ${catalog.dsos.size}")
        assertTrue(catalog.dsos.count { it.messier == null } >= 35)
        for (d in catalog.dsos) {
            assertNotNull(catalog.constellation(d.con), "${d.id}: неизвестное созвездие «${d.con}»")
            assertTrue(d.difficulty in 1..3, "${d.id}: сложность ${d.difficulty}")
            assertTrue(d.nameRu.isNotBlank() && d.nameEn.isNotBlank() && d.nameUk.isNotBlank(), "${d.id}: нет названия на одном из языков")
            assertTrue(
                d.descriptionRu.isNotBlank() && d.descriptionEn.isNotBlank() && d.descriptionUk.isNotBlank(),
                "${d.id}: нет описания на одном из языков",
            )
        }
        val required = listOf(
            "GC", "MWCYG", "MWSCT", "RHOOPH", "NGC869", "NGC7000", "IC5070", "NGC2237", "NGC2244", "NGC1499", "IC1805", "IC1848",
            "NGC6960", "NGC6992", "IC434", "BARNARD_LOOP", "NGC3372", "NGC5139", "NGC104", "LMC", "SMC", "NGC253", "NGC4565",
            "NGC891", "IC1396", "NGC6888", "NGC457", "NGC7293", "HYADES", "Cr399", "NGC6231", "Mel20", "Mel111", "NGC2070",
            "NGC4755", "IC2602",
        )
        for (id in required) assertNotNull(catalog.dso(id), "нет объекта $id")

        // украинские названия созвездий и звёзд
        assertTrue(catalog.constellations.all { it.nameUk.isNotBlank() }, "не у всех созвездий есть nameUk")
        val noUk = catalog.stars.filter { it.nameRu != null && it.nameUk.isNullOrBlank() }.map { it.hip }
        assertTrue(noUk.isEmpty(), "нет украинских имён у HIP ${noUk.take(10)} (всего ${noUk.size})")

        // поиск и обозначения
        assertEquals("HYADES", catalog.search("гиады").first().id)
        assertTrue(catalog.dso("HYADES")!!.nameRu.contains("Гиад"))
        // внутренние id объектов вне каталогов — не обозначения: в заголовках их быть не должно
        for (id in listOf("HYADES", "BARNARD_LOOP", "MWCYG", "GC", "RHOOPH", "PIPE", "LMC", "SMC", "MWSCT")) {
            val d = catalog.dso(id) ?: continue
            assertFalse(d.isCatalogued, id)
            assertEquals("", d.designation, id)
            assertTrue(d.name.isNotBlank(), "у $id должно быть название")
        }
        assertEquals("M31", catalog.dso("M31")!!.designation)
        assertEquals("NGC 7000", catalog.dso("NGC7000")!!.designation)
        assertEquals("Cr 399", catalog.dso("Cr399")!!.designation)
        assertEquals("Mel 20", catalog.dso("Mel20")!!.designation)
        // у всех объектов каталога: либо каталожный номер, либо название
        for (d in catalog.dsos) assertTrue(d.designation.isNotEmpty() || d.name.isNotBlank(), d.id)
        assertEquals("NGC7000", catalog.search("северная америка").first().id)
        assertEquals("NGC7000", catalog.dso("NGC 7000")!!.id)
        assertEquals("M1", catalog.search("Крабоподібна").first().id)

        // координаты, введённые вручную или проверенные по SIMBAD
        val lmc = catalog.dso("LMC")!!
        assertTrue(lmc.decDeg < -60)
        assertEquals(80.9, lmc.raDeg, 1.0)
        assertEquals(-69.8, lmc.decDeg, 1.0)
        val smc = catalog.dso("SMC")!!
        assertEquals(13.2, smc.raDeg, 1.0)
        assertEquals(-72.8, smc.decDeg, 1.0)
        val hyades = catalog.dso("HYADES")!!
        assertEquals(66.7, hyades.raDeg, 1.0)
        assertEquals(15.9, hyades.decDeg, 1.0)
        val needle = catalog.dso("NGC4565")!!
        assertEquals(189.09, needle.raDeg, 0.1)
        assertEquals(25.99, needle.decDeg, 0.1)

        // названия на разных языках
        assertTrue(L10n.with(Lang.EN) { catalog.dso("M1")!!.name }.contains("Crab"))
        assertEquals("Велика Ведмедиця", L10n.with(Lang.UK) { catalog.constellation("UMa")!!.name })
        assertEquals("Плеяди", L10n.with(Lang.UK) { catalog.dso("M45")!!.name })
        assertEquals("Сіріус", L10n.with(Lang.UK) { catalog.star(32349)!!.displayName })
        assertEquals("Andromeda Galaxy", L10n.with(Lang.EN) { catalog.dso("M31")!!.name })
        assertTrue(L10n.with(Lang.UK) { catalog.dso("NGC7000")!!.description }.contains("Денеб"))
    }

    @Test
    fun hitById() {
        assertEquals("Орион", catalog.hit("CON:Ori")!!.title)
        assertEquals("Марс", catalog.hit("BODY:MARS")!!.title)
        assertEquals("Вега", catalog.hit("HIP:91262")!!.title)
        assertEquals(null, catalog.hit("CON:Xyz"))
    }
}
