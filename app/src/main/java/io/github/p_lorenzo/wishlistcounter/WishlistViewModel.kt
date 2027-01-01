package io.github.p_lorenzo.wishlistcounter

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate

data class UiState(
    val games: List<Game> = emptyList(),
    val reports: Map<Long, List<DailyReport>> = emptyMap(),
    val salesReports: Map<Long, List<SalesReport>> = emptyMap(),
    val community: Map<Long, CommunitySnapshot?> = emptyMap(),
    val selectedId: Long? = null,
    val appearance: Appearance = Appearance.SYSTEM,
    val hasKey: Boolean = false,
    val busy: Boolean = false,
    val status: String = "",
    val lastSync: Map<Long, String?> = emptyMap(),
    val ready: Boolean = false,
    val demo: Boolean = false,
)

class WishlistViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as WishlistApplication
    private val mutable = MutableStateFlow(UiState())
    val state = mutable.asStateFlow()

    init {
        reload()
    }

    fun select(id: Long) {
        mutable.update { it.copy(selectedId = id) }
    }

    fun reload() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() = withContext(Dispatchers.IO) {
        val games = app.store.games()
        mutable.update { current ->
            current.copy(
                games = games,
                reports = games.associate { it.id to app.store.reports(it.id) },
                salesReports = games.associate { it.id to app.store.salesReports(it.id) },
                community = games.associate { it.id to app.store.community(it.id) },
                selectedId = current.selectedId?.takeIf { id -> games.any { it.id == id } } ?: games.firstOrNull()?.id,
                appearance = app.preferences.appearance,
                hasKey = app.key.read() != null,
                lastSync = games.associate { it.id to app.store.lastSync(it.id) },
                ready = true,
                demo = app.preferences.demo,
            )
        }
    }

    private fun operation(block: suspend () -> String) {
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true, status = "Working…") }
        viewModelScope.launch {
            try {
                val message = withContext(Dispatchers.IO) { block() }
                load()
                mutable.update { it.copy(status = message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SteamFailure) {
                load()
                mutable.update { it.copy(status = e.message ?: "Steam request failed.") }
            } catch (_: Exception) {
                load()
                mutable.update { it.copy(status = "Could not complete this action. Your saved data is still available.") }
            } finally {
                mutable.update { it.copy(busy = false) }
            }
        }
    }

    /** Steam is never contacted for the fictional demo games. */
    private fun steamOperation(block: suspend () -> String) = operation {
        if (app.preferences.demo) "Not available with demo data. Exit the demo to use your own games." else block()
    }

    fun startDemo() = operation {
        locked { app.startDemo() }
        WishlistWidget.updateAll(app)
        "Showing synthetic demo data."
    }

    fun stopDemo() = operation {
        locked { app.stopDemo() }
        WishlistWidget.updateAll(app)
        "Demo data removed."
    }

    private suspend fun locked(block: () -> Unit) = app.sync.mutex.withLock { block() }

    fun addGame(id: Long, fallbackName: String) = steamOperation {
        if (app.store.games().any { it.id == id }) return@steamOperation "That AppID is already monitored."
        var metadata: Game? = null
        try {
            metadata = app.client.metadata(id)
        } catch (_: SteamFailure) {
            /* Private or unavailable store pages can be added manually. */
        }
        val game = metadata ?: Game(id, fallbackName.trim().ifBlank { "App $id" })
        app.store.saveGame(game)
        runCatching { app.store.saveCommunity(app.client.communitySnapshot(id)) }
        mutable.update { it.copy(selectedId = id) }
        WishlistWidget.updateAll(app)
        if (metadata == null) "Game added with manual details. The public store page was unavailable."
        else "${game.name} added from Steam. Sync to load private wishlist & sales reports."
    }

    fun refreshMetadata(game: Game) = steamOperation {
        runCatching { app.store.saveCommunity(app.client.communitySnapshot(game.id, app.store.community(game.id))) }
        val metadata = app.client.metadata(game.id) ?: return@steamOperation "Community stats refreshed; no public store metadata available."
        app.store.saveGame(metadata.copy(baseline = game.baseline, baselineDate = game.baselineDate))
        WishlistWidget.updateAll(app)
        "Store metadata & community stats refreshed."
    }

    fun refreshCommunity(game: Game) = steamOperation {
        val snapshot = app.client.communitySnapshot(game.id, app.store.community(game.id))
        app.store.saveCommunity(snapshot)
        "Store & community metrics updated."
    }

    fun saveKey(value: String) = steamOperation {
        locked {
            app.key.save(value)
            app.store.resetSalesProgress()
        }
        "Financial key saved on this device."
    }

    fun removeKey() = operation {
        locked { app.key.clear() }
        "Financial key removed. Cached reports remain available."
    }

    fun sync(from: LocalDate) = operation {
        if (app.preferences.demo) {
            locked { app.startDemo() }
            return@operation "Demo data regenerated through today."
        }
        app.sync.sync(from) { progress -> mutable.update { it.copy(status = progress) } }
    }

    fun setAppearance(value: Appearance) {
        app.preferences.appearance = value
        mutable.update { it.copy(appearance = value) }
        viewModelScope.launch(Dispatchers.IO) { WishlistWidget.updateAll(app) }
    }

    fun saveBaseline(game: Game, count: Long?, date: LocalDate?) = operation {
        app.store.saveGame(game.copy(baseline = count, baselineDate = date?.toString()))
        WishlistWidget.updateAll(app)
        if (count == null) "Baseline removed. Using cumulative cached reports."
        else "Baseline saved. Daily balances are now anchored to this count."
    }

    fun removeGame(game: Game) = steamOperation {
        locked {
            app.store.removeGame(game.id)
            app.preferences.clearRule(game.id)
        }
        WishlistWidget.updateAll(app)
        "${game.name} removed from this device."
    }

    fun clearAll() = operation {
        locked { app.clearAll() }
        app.scheduleSync()
        WishlistWidget.updateAll(app)
        "All local games, reports, preferences, and credentials deleted."
    }

    fun setRule(game: Game, rule: AlertRule) = operation {
        app.preferences.saveRule(game.id, rule)
        if (!rule.enabled) app.store.consumePending(game.id, app.store.pending(game.id))
        "Notification preferences saved for ${game.name}."
    }
}
