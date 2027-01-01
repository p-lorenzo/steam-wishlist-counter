package io.github.p_lorenzo.wishlistcounter

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalTime

private const val WISHLIST_REQUESTS_PER_SYNC = 90
private const val SALES_DATES_PER_SYNC = 45

class SyncEngine(
    private val app: Context,
    private val currentStore: () -> LocalStore,
    private val preferences: Preferences,
    private val client: SteamClient,
    private val readKey: () -> String?,
    private val today: () -> LocalDate = ::utcToday,
    private val pauseMillis: Long = 180,
) {
    val mutex = Mutex()

    private class WishlistPlan(val game: Game, val dates: ArrayDeque<LocalDate>, val checks: Map<String, String>, val initialized: Boolean)

    suspend fun sync(from: LocalDate? = null, onProgress: (String) -> Unit = {}): String = mutex.withLock {
        if (preferences.demo) return@withLock "Demo data does not connect to Steam."
        val store = currentStore()
        val games = store.games()
        if (games.isEmpty()) return@withLock "Add a game first."

        // 1. Refresh public Store & Community snapshot (CCU, Reviews, Achievements, Price) for all games
        for (game in games) {
            onProgress("${game.name} · Store & reviews")
            try {
                store.saveCommunity(client.communitySnapshot(game.id, store.community(game.id)))
            } catch (_: SteamFailure) {
                /* Public data is best-effort; the previous snapshot stays cached. */
            }
        }

        val key = readKey() ?: return@withLock "Store & community refreshed. Add your Financial API key in Settings for wishlists & sales."
        val today = today()
        val cutoff = today.minusDays(365)
        try {
            val failures = linkedMapOf<String, SteamFailure>()
            val wishlists = syncWishlists(store, games, maxOf(from ?: today.minusDays(29), cutoff), today, key, failures, onProgress)
            val sales = try {
                syncSales(store, games.map { it.id }.toSet(), cutoff, key, onProgress)
            } catch (e: SteamFailure) {
                failures["Sales"] = e
                Progress(0, false)
            }
            val updated = wishlists.updated + sales.updated
            if (failures.isNotEmpty()) {
                throw SteamFailure(
                    "$updated reports saved, but ${failures.keys.joinToString()} could not be synchronized. ${failures.values.first().message}",
                    failures.values.any { it.retryable },
                )
            }
            if (wishlists.incomplete || sales.incomplete) "$updated reports saved. Sync again to continue historical import."
            else "Wishlists, sales & community data synchronized ($updated updates)."
        } finally {
            WishlistWidget.updateAll(app)
        }
    }

    private class Progress(val updated: Int, val incomplete: Boolean)

    /** Requests are shared one day at a time, newest first, so one long history cannot starve other games. */
    private suspend fun syncWishlists(
        store: LocalStore,
        games: List<Game>,
        start: LocalDate,
        today: LocalDate,
        key: String,
        failures: MutableMap<String, SteamFailure>,
        onProgress: (String) -> Unit,
    ): Progress {
        val plans = games.map { game ->
            val checks = store.wishlistChecks(game.id)
            val first = store.minDate(game.id)?.let(LocalDate::parse)?.let { maxOf(it, start) } ?: start
            val dates = generateSequence(today) { it.minusDays(1) }.takeWhile { it >= first }
                .filter { needsWishlistRequest(it, checks[it.toString()]?.let(LocalDate::parse)) }
            WishlistPlan(game, ArrayDeque(dates.toList()), checks, store.initialized(game.id))
        }
        var requested = 0
        var updated = 0
        while (requested < WISHLIST_REQUESTS_PER_SYNC && plans.any { it.dates.isNotEmpty() }) {
            for (plan in plans) {
                if (requested >= WISHLIST_REQUESTS_PER_SYNC) break
                val date = plan.dates.removeFirstOrNull() ?: continue
                val id = plan.game.id
                onProgress("${plan.game.name} · Wishlists $date")
                requested++
                val result = try {
                    client.wishlist(id, date, key)
                } catch (e: SteamFailure) {
                    if (e.retryable) throw e
                    // For example an AppID outside this partner account: the other games must still sync.
                    failures[plan.game.name] = e
                    plan.dates.clear()
                    continue
                }
                result.minimumDate?.let { minimum ->
                    store.setMinDate(id, minimum)
                    plan.dates.removeAll { it < LocalDate.parse(minimum) }
                }
                result.report?.let {
                    val wasProvisional = plan.checks.containsKey(date.toString())
                    store.saveReport(it, plan.initialized && (date >= today.minusDays(1) || wasProvisional))
                    store.saveBreakdowns(id, date.toString(), "country", result.countries)
                    store.saveBreakdowns(id, date.toString(), "language", result.languages)
                    updated++
                }
                store.markWishlistChecked(id, date.toString(), today.toString())
                delay(pauseMillis)
            }
        }
        for (plan in plans) {
            if (plan.game.name in failures) continue
            store.finishSync(plan.game.id, store.reports(plan.game.id).any { it.date == today.minusDays(1).toString() })
            deliverAlert(store, plan.game)
        }
        return Progress(updated, plans.any { it.dates.isNotEmpty() })
    }

    /** Changed dates are queued on disk before the cursor moves, so an interrupted import always resumes. */
    private suspend fun syncSales(store: LocalStore, appIds: Set<Long>, cutoff: LocalDate, key: String, onProgress: (String) -> Unit): Progress {
        onProgress("Checking partner sales dates…")
        val cursor = if (store.hasUncoveredSales(appIds)) 0L else preferences.salesCursor
        val changed = client.changedSalesDates(cursor, key)
        store.enqueueSalesDates(changed.dates.filter { it >= cutoff.toString() })
        preferences.salesCursor = changed.highwatermark
        store.markSalesCovered(appIds)

        val queue = store.queuedSalesDates()
        var updated = 0
        for (date in queue.take(SALES_DATES_PER_SYNC)) {
            onProgress("Sales & revenue · $date")
            val sales = client.detailedSalesForDate(date, appIds, key)
            store.replaceSalesForDate(date, appIds, sales)
            updated += sales.size
            delay(pauseMillis)
        }
        return Progress(updated, queue.size > SALES_DATES_PER_SYNC)
    }

    private fun deliverAlert(store: LocalStore, game: Game) {
        val count = store.pending(game.id)
        val rule = preferences.rule(game.id)
        if (!rule.enabled) {
            if (count > 0) store.consumePending(game.id, count)
            return
        }
        if (count < rule.threshold || inQuietHours(rule, LocalTime.now())) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && android.os.Build.VERSION.SDK_INT >= 33) return
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel("wishlist-updates", "Wishlist updates", NotificationManager.IMPORTANCE_DEFAULT))
        val channel = manager.getNotificationChannel("wishlist-updates")
        if (channel.importance == NotificationManager.IMPORTANCE_NONE) return
        val intent = Intent(app, MainActivity::class.java).putExtra("app_id", game.id).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending = PendingIntent.getActivity(app, game.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val date = store.reports(game.id).lastOrNull()?.date ?: "unknown"
        manager.notify(
            game.id.hashCode(),
            NotificationCompat.Builder(app, "wishlist-updates").setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${game.name}: +$count wishlist additions")
                .setContentText("New additions detected on sync. Latest GMT report: $date.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$count new additions detected since your previous alert. Latest GMT report: $date. Steam reports are not real-time."))
                .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true).build(),
        )
        store.consumePending(game.id, count)
    }
}
