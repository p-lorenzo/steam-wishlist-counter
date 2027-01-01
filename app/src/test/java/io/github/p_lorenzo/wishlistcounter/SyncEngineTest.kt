package io.github.p_lorenzo.wishlistcounter

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SyncEngineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val steam = FakeSteam()
    private lateinit var store: LocalStore
    private lateinit var preferences: Preferences
    private var today = LocalDate.parse("2026-12-20")

    /** Answers the same URLs as Steam and records what was asked. */
    private class FakeSteam {
        val adds = mutableMapOf<Pair<Long, String>, Long>()
        val changedDates = mutableListOf<String>()
        val sales = mutableMapOf<String, List<Pair<Long, Long>>>()
        val wishlistRequests = mutableListOf<Pair<Long, String>>()
        val salesRequests = mutableListOf<String>()
        var forbiddenApp: Long? = null
        var salesFailure: SteamFailure? = null
        var offline = false

        fun answer(url: String, key: String?): JSONObject {
            if (offline) throw SteamFailure("offline", true)
            val query = url.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            assertEquals("The key may only reach the partner host", url.startsWith("https://partner.steam-api.com/"), key != null)
            return when {
                "GetAppWishlistReporting" in url -> {
                    val id = query.getValue("appid").toLong()
                    val date = query.getValue("date")
                    wishlistRequests += id to date
                    if (id == forbiddenApp) throw SteamFailure("rejected")
                    val response = JSONObject().put("app_min_date", "2020-01-01")
                    adds[id to date]?.let {
                        response.put("appid", id).put("date", date).put(
                            "wishlist_summary",
                            JSONObject().put("wishlist_adds", it).put("wishlist_deletes", 0).put("wishlist_purchases", 0).put("wishlist_gifts", 0),
                        )
                    }
                    JSONObject().put("response", response)
                }
                "GetChangedDatesForPartner" in url -> {
                    salesFailure?.let { throw it }
                    val cursor = query.getValue("highwatermark").toInt()
                    JSONObject().put("response", JSONObject().put("dates", JSONArray(changedDates.drop(cursor))).put("result_highwatermark", changedDates.size.toString()))
                }
                "GetDetailedSales" in url -> {
                    val date = query.getValue("date")
                    if (query["highwatermark_id"] == "0") salesRequests += date
                    val rows = if (query["highwatermark_id"] == "0") sales[date].orEmpty() else emptyList()
                    JSONObject().put("response", JSONObject().put("max_id", "7").put("results", JSONArray(rows.map { (id, units) ->
                        JSONObject().put("primary_appid", id).put("gross_units_sold", units).put("net_units_sold", units).put("net_sales_usd", "1.0000")
                    })))
                }
                else -> JSONObject()
            }
        }
    }

    private fun engine() = SyncEngine(context, { store }, preferences, SteamClient(steam::answer), { "key" }, { today }, pauseMillis = 0)
    private fun sync(from: LocalDate? = null) = runBlocking { engine().sync(from) }

    @Before fun setUp() {
        store = LocalStore(context, "sync-test.db")
        preferences = Preferences(context)
        store.saveGame(Game(1, "One"))
    }

    @After fun tearDown() {
        store.close()
        context.deleteDatabase("sync-test.db")
        preferences.clear()
    }

    @Test fun `a partial day is requested again after being offline`() {
        steam.adds[1L to "2026-12-20"] = 3
        sync()
        steam.adds[1L to "2026-12-20"] = 40
        today = today.plusDays(5)
        sync()
        assertEquals(40L, store.reports(1).single { it.date == "2026-12-20" }.adds)
    }

    @Test fun `final days are not requested again even without a report`() {
        sync()
        steam.wishlistRequests.clear()
        sync()
        assertEquals(listOf("2026-12-20", "2026-12-19"), steam.wishlistRequests.map { it.second })
    }

    @Test fun `history older than ninety empty days is eventually imported`() {
        val old = today.minusDays(200).toString()
        steam.adds[1L to old] = 5
        repeat(3) { sync(today.minusDays(300)) }
        assertEquals(listOf(old), store.reports(1).map { it.date })
    }

    @Test fun `a long history does not starve another game`() {
        store.saveGame(Game(2, "Two"))
        steam.adds[2L to today.toString()] = 9
        sync(today.minusDays(365))
        assertEquals(9L, store.reports(2).single().adds)
        assertEquals(90, steam.wishlistRequests.size)
    }

    @Test fun `one rejected game does not block the others and is reported`() {
        store.saveGame(Game(2, "Two"))
        steam.forbiddenApp = 1
        steam.adds[2L to today.toString()] = 9
        val error = assertThrows(SteamFailure::class.java) { sync() }
        assertTrue(error.message!!, "One could not be synchronized" in error.message!!)
        assertEquals(9L, store.reports(2).single().adds)
        assertNull(store.lastSync(1))
        assertNotNull(store.lastSync(2))
    }

    @Test fun `sales history beyond one batch is imported by later runs`() {
        repeat(100) { steam.changedDates += today.minusDays(it.toLong()).toString() }
        steam.changedDates.forEach { steam.sales[it] = listOf(1L to 2L) }
        assertTrue("Sync again" in sync())
        assertEquals(45, store.salesReports(1).size)
        sync()
        sync()
        assertEquals(100, store.salesReports(1).size)
        assertEquals("No date may be downloaded twice", 100, steam.salesRequests.size)
    }

    @Test fun `a game added later receives sales already behind the cursor`() {
        steam.changedDates += "2026-12-01"
        steam.sales["2026-12-01"] = listOf(1L to 2L, 2L to 8L)
        sync()
        store.saveGame(Game(2, "Two"))
        sync()
        assertEquals(8L, store.salesReports(2).single().netUnits)
        store.removeGame(2)
        store.saveGame(Game(2, "Two"))
        sync()
        assertEquals(8L, store.salesReports(2).single().netUnits)
    }

    @Test fun `a recalculated date replaces sales that disappeared`() {
        steam.changedDates += "2026-12-01"
        steam.sales["2026-12-01"] = listOf(1L to 2L)
        sync()
        steam.sales.clear()
        steam.changedDates += "2026-12-01"
        sync()
        assertTrue(store.salesReports(1).isEmpty())
    }

    @Test fun `a sales failure is reported while wishlists are kept`() {
        steam.adds[1L to today.toString()] = 4
        steam.salesFailure = SteamFailure("sales down", true)
        val error = assertThrows(SteamFailure::class.java) { sync() }
        assertTrue("Sales" in error.message!! && error.retryable)
        assertEquals(1, store.reports(1).size)
    }

    @Test fun `offline refresh keeps the cached community snapshot`() {
        store.saveCommunity(CommunitySnapshot(1, steamPositive = 12, priceFormatted = "$9.99"))
        steam.offline = true
        assertThrows(SteamFailure::class.java) { sync() }
        assertEquals(12L, store.community(1)!!.steamPositive)
        assertEquals("$9.99", store.community(1)!!.priceFormatted)
    }

    @Test fun `a partly failed refresh keeps only the parts Steam did not answer`() {
        val previous = CommunitySnapshot(1, currentPlayers = 50, steamPositive = 12, priceFormatted = "$9.99")
        val client = SteamClient { url, _ ->
            if ("purchase_type=steam" in url) JSONObject("""{"query_summary":{"total_positive":20,"total_negative":1}}""") else throw SteamFailure("down", true)
        }
        val snapshot = runBlocking { client.communitySnapshot(1, previous) }
        assertEquals(20L, snapshot.steamPositive)
        assertEquals("$9.99", snapshot.priceFormatted)
        assertNull("An old player count must not look live", snapshot.currentPlayers)
    }

    @Test fun `version 2 databases keep reports and recheck them`() {
        val file = context.getDatabasePath("migration-test.db")
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE games(id INTEGER PRIMARY KEY,name TEXT NOT NULL,description TEXT NOT NULL,header TEXT NOT NULL,website TEXT NOT NULL,baseline INTEGER,baseline_date TEXT)")
            db.execSQL("CREATE TABLE reports(app_id INTEGER NOT NULL,date TEXT NOT NULL,adds INTEGER NOT NULL,deletes INTEGER NOT NULL,purchases INTEGER NOT NULL,gifts INTEGER NOT NULL,win_adds INTEGER NOT NULL DEFAULT 0,mac_adds INTEGER NOT NULL DEFAULT 0,linux_adds INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(app_id,date))")
            db.execSQL("CREATE TABLE sync_state(app_id INTEGER PRIMARY KEY,initialized INTEGER NOT NULL DEFAULT 0,pending INTEGER NOT NULL DEFAULT 0,min_date TEXT,last_sync TEXT)")
            db.execSQL("INSERT INTO reports(app_id,date,adds,deletes,purchases,gifts) VALUES(1,'2026-12-01',7,0,0,0)")
            db.execSQL("INSERT INTO sync_state(app_id,initialized) VALUES(1,1)")
            db.version = 2
        }
        LocalStore(context, "migration-test.db").use { migrated ->
            assertEquals(7L, migrated.reports(1).single().adds)
            assertTrue(migrated.initialized(1))
            assertTrue(migrated.wishlistChecks(1).isEmpty())
            assertTrue(migrated.hasUncoveredSales(listOf(1)))
        }
        context.deleteDatabase("migration-test.db")
    }

    @Test fun `breakdown shares and achievement extremes describe the full data`() {
        val entries = (1..10).map { BreakdownEntry("$it", "$it", 10, 10) }
        assertEquals(10.0, breakdownShare(10, entries) { it.adds }, 0.001)
        val kept = achievementExtremes((1..100).map { AchievementStat("$it", it.toDouble()) })
        assertEquals(100.0, kept.first().percent, 0.0)
        assertEquals(1.0, kept.last().percent, 0.0)
    }

    @Test fun `demo data is complete and never contacts Steam`() {
        DemoData.populate(store, today)
        for (game in store.games()) {
            val reports = store.reports(game.id)
            assertTrue(reports.all { derivedBalance(game, reports, LocalDate.parse(it.date)) != null })
        }
        assertTrue(store.salesReports(DemoData.appIds.first()).isNotEmpty())
        preferences.demo = true
        steam.offline = true
        assertTrue("Demo data" in sync())
    }
}
