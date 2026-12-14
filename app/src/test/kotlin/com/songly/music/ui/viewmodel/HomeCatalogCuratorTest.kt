package com.songly.music.ui.viewmodel

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCatalogCuratorTest {

    @Test
    fun `seasonal category adapts to Holi, Eid, Diwali, and Shaadi seasons`() {
        val holi = HomeCatalogCurator.seasonalCategory(Calendar.MARCH, 15, hijriMonth = 4, hijriDay = 5)
        assertEquals("Holi Rang Barse", holi.title)

        val eid = HomeCatalogCurator.seasonalCategory(Calendar.MARCH, 20, hijriMonth = 10, hijriDay = 1)
        assertEquals("Eid Mubarak Special", eid.title)

        val shaadiDec = HomeCatalogCurator.seasonalCategory(Calendar.DECEMBER, 14, hijriMonth = 6, hijriDay = 4)
        assertEquals("Shaadi & Sangeet Season", shaadiDec.title)

        val diwali = HomeCatalogCurator.seasonalCategory(Calendar.NOVEMBER, 1, hijriMonth = 4, hijriDay = 10)
        assertEquals("Diwali Lights & Vibes", diwali.title)
    }

    @Test
    fun `home categories contain all core editorial shelves`() {
        val cal = Calendar.getInstance().apply {
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 14)
        }
        val titles = HomeCatalogCurator.buildHomeCategories(cal, variantSeed = 0).map { it.title }
        assertTrue(titles.contains("DANCING ON YOUR OWN"))
        assertTrue(titles.contains("Featured For You"))
        assertTrue(titles.contains("New Releases"))
        assertTrue(titles.contains("Bridal Entry"))
        assertTrue(titles.contains("90s Throwback"))
        assertTrue(titles.contains("Old School Romance"))

        val qDay0 = HomeCatalogCurator.buildHomeCategories(cal, variantSeed = 0).first().query
        val qDay1 = HomeCatalogCurator.buildHomeCategories(cal, variantSeed = 1).first().query
        assertTrue(qDay0 != qDay1)
    }
}
