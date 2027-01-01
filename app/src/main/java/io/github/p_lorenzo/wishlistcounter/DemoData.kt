package io.github.p_lorenzo.wishlistcounter

import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/** Synthetic reports for two fictional games, so every screen can be explored without a financial key. */
object DemoData {
    private const val RELEASED = 4_294_967_001L
    private const val UPCOMING = 4_294_967_002L
    private const val DAYS = 120
    private const val DAYS_SINCE_RELEASE = 60
    private const val PRICE_MICROS = 199_900L

    val appIds = listOf(RELEASED, UPCOMING)

    fun artwork(appId: Long): Int? = when (appId) {
        RELEASED -> R.drawable.demo_mosslight
        UPCOMING -> R.drawable.demo_orbital
        else -> null
    }

    fun populate(store: LocalStore, today: LocalDate) {
        store.clear()
        store.saveGame(Game(RELEASED, "Mosslight", "Relight forgotten shrines and guide a wandering forest home. A fictional game used for demo data."))
        store.saveGame(Game(UPCOMING, "Orbital", "Rebuild a drifting station one module at a time. A fictional, unreleased game used for demo data."))
        for (id in appIds) {
            val random = Random(id)
            for (age in DAYS - 1 downTo 0) {
                val date = today.minusDays(age.toLong())
                val report = wishlistReport(id, date, age, random)
                store.saveReport(report, allowAlert = false)
                store.saveBreakdowns(id, date.toString(), "country", split(report, Countries))
                store.saveBreakdowns(id, date.toString(), "language", split(report, Languages))
                if (id == RELEASED && age <= DAYS_SINCE_RELEASE) {
                    store.replaceSalesForDate(date.toString(), listOf(id), listOf(salesReport(date, age, random)))
                }
            }
            store.saveCommunity(if (id == RELEASED) releasedCommunity(today) else CommunitySnapshot(id, releaseDate = "Coming soon", updatedAt = today.toString()))
            store.finishSync(id, initialize = true)
        }
    }

    private fun wishlistReport(id: Long, date: LocalDate, age: Int, random: Random): DailyReport {
        val launchBoost = if (id == RELEASED && age <= DAYS_SINCE_RELEASE) 220 / (1 + DAYS_SINCE_RELEASE - age) else 0
        val adds = 45L + (DAYS - age) / 3 + random.nextInt(30) + launchBoost
        val released = id == RELEASED && age <= DAYS_SINCE_RELEASE
        val linux = adds * 14 / 100
        val mac = adds * 6 / 100
        return DailyReport(
            appId = id,
            date = date.toString(),
            adds = adds,
            deletes = adds * 12 / 100,
            purchases = if (released) adds * 24 / 100 else 0,
            gifts = if (released) adds * 2 / 100 else 0,
            windowsAdds = adds - linux - mac,
            macAdds = mac,
            linuxAdds = linux,
        )
    }

    private fun salesReport(date: LocalDate, age: Int, random: Random): SalesReport {
        val gross = 22L + random.nextInt(14) + 300 / (1 + DAYS_SINCE_RELEASE - age)
        val returned = gross * 7 / 100
        val grossMicros = gross * PRICE_MICROS
        val returnedMicros = returned * PRICE_MICROS
        return SalesReport(RELEASED, date.toString(), gross, returned, gross - returned, random.nextLong(6), grossMicros, returnedMicros, (grossMicros - returnedMicros) * 90 / 100)
    }

    private fun split(report: DailyReport, weights: List<Pair<String, Int>>): List<BreakdownEntry> = weights.map { (label, percent) ->
        BreakdownEntry(label, label, report.adds * percent / 100, report.net * percent / 100)
    }

    private fun releasedCommunity(today: LocalDate): CommunitySnapshot {
        fun review(id: Int, positive: Boolean, steam: Boolean, hours: Double, language: String, text: String) =
            ReviewItem("demo-$id", positive, steam, hours, today.minusDays(id.toLong()).atStartOfDay(ZoneOffset.UTC).toEpochSecond(), language, text)
        return CommunitySnapshot(
            appId = RELEASED,
            currentPlayers = 1_248,
            scoreDesc = "Very Positive",
            steamPositive = 428,
            steamNegative = 24,
            allPositive = 489,
            allNegative = 27,
            priceFormatted = "$19.99",
            releaseDate = today.minusDays(DAYS_SINCE_RELEASE.toLong()).format(DateTimeFormatter.ofPattern("d MMM, yyyy", Locale.ENGLISH)),
            reviews = listOf(
                review(1, true, true, 4.8, "english", "I planned to play for twenty minutes. Two hours later I was still following lanterns into the woods."),
                review(2, true, true, 8.3, "english", "The way the forest changes as you relight each shrine makes backtracking feel like exploring."),
                review(3, false, true, 1.6, "german", "Beautiful, but the map is hard to read at night."),
                review(5, true, false, 11.2, "french", "A calm adventure with a wonderful soundtrack."),
            ),
            achievements = listOf(
                "First Light" to 91.2, "Into the Woods" to 78.4, "Lantern Keeper" to 61.0, "Old Roots" to 42.7,
                "Moonlit Path" to 27.5, "Every Shrine" to 11.8, "Forest Whisperer" to 4.1, "No Light Needed" to 0.9,
            ).map { (name, percent) -> AchievementStat(name, percent) },
            updatedAt = today.toString(),
        )
    }

    private val Countries = listOf("United States" to 31, "China" to 17, "Germany" to 12, "Japan" to 9, "United Kingdom" to 8, "France" to 7, "Brazil" to 6, "Canada" to 5)
    private val Languages = listOf("english" to 46, "schinese" to 17, "german" to 12, "japanese" to 9, "french" to 8, "brazilian" to 6)
}
