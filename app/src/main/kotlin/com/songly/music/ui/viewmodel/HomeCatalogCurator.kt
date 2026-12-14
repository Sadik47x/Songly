package com.songly.music.ui.viewmodel

import java.time.LocalDate
import java.time.chrono.HijrahDate
import java.time.temporal.ChronoField
import java.util.Calendar
import kotlin.math.abs

data class CuratedCategorySpec(
    val id: String,
    val title: String,
    val eyebrow: String,
    val query: String
)

object HomeCatalogCurator {

    /**
     * [hijriMonth] uses standard 1..12 Hijri calendar months (9 = Ramadan, 10 = Shawwal, 12 = Dhu al-Hijjah).
     */
    fun seasonalCategory(
        gregorianMonth: Int,
        gregorianDay: Int,
        hijriMonth: Int,
        hijriDay: Int,
        variantSeed: Int = 0
    ): CuratedCategorySpec {
        fun pick(variants: List<String>): String = variants[abs(variantSeed) % variants.size]

        // 1. Eid al-Fitr (late Ramadan 24..30 or early Shawwal 1..10) or Eid al-Adha (Dhu al-Hijjah 6..15)
        val isEidAlFitr = (hijriMonth == 9 && hijriDay >= 24) || (hijriMonth == 10 && hijriDay <= 10)
        val isEidAlAdha = (hijriMonth == 12 && hijriDay in 6..15)
        if (isEidAlFitr || isEidAlAdha) {
            return CuratedCategorySpec(
                id = "curated_seasonal_eid",
                title = "Eid Mubarak Special",
                eyebrow = "FESTIVE QAWWALI & CELEBRATION",
                query = pick(
                    listOf(
                        "eid mubarak sufi qawwali bollywood festive celebration songs",
                        "kun faya kun bhar do jholi meri qawwali sufi festive hits",
                        "eid special ghazal bollywood romantic celebration tracks"
                    )
                )
            )
        }

        // 2. Holi season (March + late Feb)
        if (gregorianMonth == Calendar.MARCH || (gregorianMonth == Calendar.FEBRUARY && gregorianDay >= 25)) {
            return CuratedCategorySpec(
                id = "curated_seasonal_holi",
                title = "Holi Rang Barse",
                eyebrow = "COLORS & FESTIVAL ANTHEMS",
                query = pick(
                    listOf(
                        "holi songs bollywood balam pichkari rang barse dance hits",
                        "do me a favour lets play holi go pagal festive party songs",
                        "badri ki dulhania holi bollywood festival dj mix"
                    )
                )
            )
        }

        // 3. Valentine's Week (Feb 7..16)
        if (gregorianMonth == Calendar.FEBRUARY && gregorianDay in 7..16) {
            return CuratedCategorySpec(
                id = "curated_seasonal_valentine",
                title = "Valentine's Love Mix",
                eyebrow = "SEASON OF ROMANCE",
                query = pick(
                    listOf(
                        "romantic hindi love songs valentine special arijit singh",
                        "best bollywood romantic hits couple date songs",
                        "soulful hindi love ballads atif aslam arijit singh"
                    )
                )
            )
        }

        // 4. Navratri / Durga Puja & Diwali
        if (gregorianMonth == Calendar.SEPTEMBER && gregorianDay >= 15 ||
            (gregorianMonth == Calendar.OCTOBER && gregorianDay <= 18)
        ) {
            return CuratedCategorySpec(
                id = "curated_seasonal_navratri",
                title = "Navratri & Garba Nights",
                eyebrow = "FESTIVE DANDIYA BEATS",
                query = pick(
                    listOf(
                        "navratri garba dandiya bollywood festive dance hits",
                        "chogada nagada sang dhol kamariya dandiya songs"
                    )
                )
            )
        }
        if ((gregorianMonth == Calendar.OCTOBER && gregorianDay > 18) ||
            (gregorianMonth == Calendar.NOVEMBER && gregorianDay <= 14)
        ) {
            return CuratedCategorySpec(
                id = "curated_seasonal_diwali",
                title = "Diwali Lights & Vibes",
                eyebrow = "FESTIVAL CELEBRATION",
                query = pick(
                    listOf(
                        "diwali celebration bollywood party festive songs",
                        "happy diwali festive hindi hits dance party mix"
                    )
                )
            )
        }

        // 5. Independence Day & Monsoon (June..August)
        if (gregorianMonth == Calendar.AUGUST && gregorianDay in 10..17) {
            return CuratedCategorySpec(
                id = "curated_seasonal_independence",
                title = "Desh Bhakti & Pride",
                eyebrow = "INDEPENDENCE SPECIAL",
                query = pick(
                    listOf(
                        "patriotic hindi songs teri mitti kesari vande mataram",
                        "chak de india maa tujhe salaam patriotic anthems"
                    )
                )
            )
        }
        if (gregorianMonth in Calendar.JUNE..Calendar.AUGUST) {
            return CuratedCategorySpec(
                id = "curated_seasonal_monsoon",
                title = "Monsoon Rain & Chai",
                eyebrow = "BAARISH ACOUSTIC SEASON",
                query = pick(
                    listOf(
                        "rain monsoon bollywood romantic songs baarish tipsy",
                        "rim jhim gire sawan barso re monsoon classics",
                        "rainy day lofi hindi acoustic chill songs"
                    )
                )
            )
        }

        // 6. Peak Indian Wedding / Shaadi Season (Nov..Feb & Apr..May)
        return CuratedCategorySpec(
            id = "curated_seasonal_shaadi",
            title = "Shaadi & Sangeet Season",
            eyebrow = "WEDDING SEASON CELEBRATION",
            query = pick(
                listOf(
                    "indian wedding sangeet dance songs shaadi baraat hits",
                    "kudmayi gallan goodiyaan london thumakda shaadi songs",
                    "punjabi bhangra wedding party dj hits sangeet mix"
                )
            )
        )
    }

    fun currentSeasonalCategory(
        nowCal: Calendar = Calendar.getInstance(),
        variantSeed: Int = 0
    ): CuratedCategorySpec {
        val localDate = LocalDate.of(
            nowCal.get(Calendar.YEAR),
            nowCal.get(Calendar.MONTH) + 1,
            nowCal.get(Calendar.DAY_OF_MONTH)
        )
        val hijri = runCatching { HijrahDate.from(localDate) }.getOrNull()
        val hMonth = hijri?.get(ChronoField.MONTH_OF_YEAR) ?: -1
        val hDay = hijri?.get(ChronoField.DAY_OF_MONTH) ?: -1
        return seasonalCategory(
            gregorianMonth = nowCal.get(Calendar.MONTH),
            gregorianDay = nowCal.get(Calendar.DAY_OF_MONTH),
            hijriMonth = hMonth,
            hijriDay = hDay,
            variantSeed = variantSeed
        )
    }

    fun buildHomeCategories(
        nowCal: Calendar = Calendar.getInstance(),
        variantSeed: Int = 0
    ): List<CuratedCategorySpec> {
        fun pick(offset: Int, variants: List<String>): String =
            variants[abs(variantSeed + offset) % variants.size]

        return listOf(
            CuratedCategorySpec(
                id = "curated_new_releases",
                title = "New Releases",
                eyebrow = "FRESH DROPS",
                query = pick(
                    0,
                    listOf(
                        "latest new hindi songs 2025 2026 trending release",
                        "new punjabi pop songs 2025 2026 diljit karan aujla",
                        "fresh english pop global new releases 2025 2026"
                    )
                )
            ),
            CuratedCategorySpec(
                id = "curated_featured_for_you",
                title = "Featured For You",
                eyebrow = "CURATED MIX",
                query = pick(
                    1,
                    listOf(
                        "trending bollywood superhit playlist india",
                        "best hindi punjabi hits mix arijit shubh ap dhillon",
                        "top international pop viral hits spotify playlist"
                    )
                )
            ),
            CuratedCategorySpec(
                id = "curated_dancing_on_your_own",
                title = "DANCING ON YOUR OWN",
                eyebrow = "DANCE YOUR STRESS AWAY",
                query = pick(
                    2,
                    listOf(
                        "upbeat bollywood dance party hits club mix",
                        "global dance pop hits dua lipa the weeknd calvin harris",
                        "high energy bollywood dj party songs"
                    )
                )
            ),
            currentSeasonalCategory(nowCal, variantSeed),
            CuratedCategorySpec(
                id = "curated_bridal_entry",
                title = "Bridal Entry",
                eyebrow = "GRAND WEDDING MOMENTS",
                query = pick(
                    3,
                    listOf(
                        "bridal entry song bollywood din shagna da dulhan entry",
                        "heer ranjha ranjha raatan lambiyan bridal walk songs",
                        "kabira madhaniya kudmayi wedding bridal entry tracks"
                    )
                )
            ),
            CuratedCategorySpec(
                id = "curated_90s_throwback",
                title = "90s Throwback",
                eyebrow = "GOLDEN ERA NOSTALGIA",
                query = pick(
                    4,
                    listOf(
                        "90s bollywood throwback hits Kumar Sanu Alka Yagnik",
                        "90s udit narayan sonu nigam superhit hindi songs",
                        "classic 90s dance romance hits shah rukh govinda"
                    )
                )
            ),
            CuratedCategorySpec(
                id = "curated_old_school_romance",
                title = "Old School Romance",
                eyebrow = "TIMELESS LOVE CLASSICS",
                query = pick(
                    5,
                    listOf(
                        "old school hindi romantic love songs evergreen 90s 2000s",
                        "kk mohit chauhan emraan hashmi romantic classics",
                        "retro bollywood love songs kishore kumar lata mangeshkar"
                    )
                )
            )
        )
    }
}
