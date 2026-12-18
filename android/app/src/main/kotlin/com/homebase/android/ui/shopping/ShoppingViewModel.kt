package com.homebase.android.ui.shopping

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homebase.android.data.model.ShoppingCategoryDto
import com.homebase.android.data.model.ShoppingCategoryRuleDto
import com.homebase.android.data.model.ShoppingItemDto
import com.homebase.android.data.model.ShoppingLineInput
import com.homebase.android.data.model.ShoppingListDto
import com.homebase.android.data.model.UpdateShoppingCategoryRequest
import com.homebase.android.data.model.ShoppingSuggestion
import com.homebase.android.data.model.ShoppingTemplateDto
import com.homebase.android.data.model.UpdateShoppingItemRequest
import com.homebase.android.data.model.UpdateShoppingListRequest
import com.homebase.android.data.cache.SnapshotStore
import com.homebase.android.data.repository.ShoppingRepository
import com.homebase.android.data.shopping.FlushDecision
import com.homebase.android.data.shopping.PendingAdd
import com.homebase.android.data.shopping.PendingCheck
import com.homebase.android.data.shopping.PendingQueue
import com.homebase.android.data.shopping.ShoppingClock
import com.homebase.android.data.shopping.ShoppingPendingAddStore
import com.homebase.android.data.shopping.ShoppingPendingStore
import com.homebase.android.data.shopping.ShoppingSnapshot
import com.homebase.android.data.shopping.ShoppingViewPrefs
import com.homebase.android.data.shopping.classifyFlush
import com.homebase.android.data.shopping.isServerUnreachable
import com.homebase.android.data.websocket.ShoppingWebSocketClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class ShoppingUiState(
    val lists: List<ShoppingListDto> = emptyList(),
    val items: List<ShoppingItemDto> = emptyList(),
    val activeListId: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    /** Item ids whose check-off has not yet been acknowledged by the backend (offline queue). */
    val pendingIds: Set<String> = emptySet(),
    /** Saved named standard lists (#215); kept in sync via the shopping WS channel. */
    val templates: List<ShoppingTemplateDto> = emptyList(),
    /** "Most used" autocomplete suggestions (#389), preloaded once; filtered client-side in the UI. */
    val suggestions: List<ShoppingSuggestion> = emptyList(),
    /**
     * The editable grocery category catalog (#411) used to group the list + drive the move-menu.
     * Initialized to [BUILTIN_CATEGORIES] (offline/first-frame fallback) and replaced by the fetched
     * catalog; reloaded on the shopping WS `CategoryChanged` event.
     */
    val categories: List<GroceryCategory> = BUILTIN_CATEGORIES,
    /**
     * The active list's OWN categories (#412), as full DTOs, for the "Kategorien verwalten" sheet —
     * excludes the shared „Sonstiges" (OTHER). Loaded when the sheet opens; empty otherwise.
     */
    val manageCategories: List<ShoppingCategoryDto> = emptyList(),
    /**
     * The active list's OWN auto-resolve rules (#501), as full DTOs, for the "Kategorien verwalten"
     * sheet's rule editor. Loaded alongside [manageCategories] when the sheet opens; empty otherwise.
     */
    val manageRules: List<ShoppingCategoryRuleDto> = emptyList(),
    /**
     * Whether the "Kategorien verwalten" sheet is currently open (#538). Drives the WS live-refresh
     * gate for [manageRules]/[manageCategories]: keying off "sheet open" instead of "list non-empty"
     * so a partner adding the *first* rule/category to an empty own-list is picked up live, and lets
     * the ViewModel clear the stale [manageRules]/[manageCategories] on dismiss.
     */
    val manageSheetOpen: Boolean = false,
    /** List vs. tile rendering (#446); persisted across launches, tiles by default (web parity). */
    val tileView: Boolean = true,
    /** Ids of items added while the server was unreachable and not yet confirmed (offline add queue). */
    val pendingAddIds: Set<String> = emptySet(),
    /**
     * True while the last request failed because the server could not be reached at all (no route /
     * timeout — e.g. VPN/Tailscale off). Drives the connection banner; cleared by the next request
     * that gets through (WS reconnect, sync, flush).
     */
    val serverUnreachable: Boolean = false,
) {
    val activeList: ShoppingListDto? get() = lists.firstOrNull { it.id == activeListId } ?: lists.firstOrNull()

    val activeIsFirst: Boolean get() = activeList != null && lists.firstOrNull()?.id == activeList?.id

    /**
     * Items in the active list. The first list also surfaces any list-less (null) item as a
     * **safety net**: lists-first (#181) means Android no longer *creates* such items (a new item
     * always gets a list) and adopts pre-existing ones into the first list on load — but that
     * migration is best-effort (a failed PUT can leave one behind), so the first list still shows
     * stragglers rather than orphaning them off-screen.
     */
    val visibleItems: List<ShoppingItemDto>
        get() {
            val id = activeList?.id ?: return items.filter { it.listId == null }
            return items.filter { it.listId == id || (activeIsFirst && it.listId == null) }
        }

    /** Count of open (unchecked) items across all lists — used for the drawer badge. */
    val openCount: Int get() = items.count { !it.checked }

    /** Not-yet-synced check-offs and adds among the items currently on screen (drives the sync banner). */
    val visiblePendingCount: Int get() = visibleItems.count { isPending(it.id) }

    fun isPending(id: String): Boolean = id in pendingIds || id in pendingAddIds
}

/**
 * Owns the shopping screen state plus the **offline-resilient check-off** machinery (issue #170,
 * parity with the web `ShoppingView`):
 *
 * Tapping a checkbox updates the UI optimistically *and* records the intent in a durable, latest-wins
 * queue ([pendingStore]) keyed by item id. A tap in a store with flaky/no wifi is therefore remembered
 * across process death and retried — never silently lost. The item carries a "not synced" marker
 * ([ShoppingUiState.pendingIds]) until the PUT lands. Three signals drain the queue: the WebSocket
 * reconnect (`ShoppingWebSocketClient.onConnected`), a `ConnectivityObserver` network-available event,
 * and a periodic backstop (flaky store wifi often regains internet without any callback firing).
 */
class ShoppingViewModel(
    private val repository: ShoppingRepository,
    private val token: String,
    private val pendingStore: ShoppingPendingStore,
    /** Emits whenever the device regains a default network (the `online`-event analog). */
    networkAvailable: Flow<Unit>,
    private val clock: ShoppingClock = ShoppingClock.System,
    private val flushIntervalMs: Long = FLUSH_INTERVAL_MS,
    /** Persisted list/tile view choice (#446); null in tests → in-memory only, tiles by default. */
    private val viewPrefs: ShoppingViewPrefs? = null,
    /**
     * Durable "last-known lists + items" cache (#517). Seeded into state on a cold start so a launch
     * with no connection shows the previous screen instead of nothing, and re-mirrored on every
     * change. null in tests that don't exercise it → no read-cache (behaves exactly as before).
     */
    private val snapshotStore: SnapshotStore<ShoppingSnapshot>? = null,
    // Resolves a repository AppError (carried by ApiException) to localized text via strings.xml (#558).
    // Default keeps the raw exception message (for tests); MainActivity injects the Context-backed one.
    private val errorText: (Throwable) -> String? = { it.message },
    /**
     * Durable queue for items added while the server is unreachable. null in tests that don't
     * exercise durability → the queue still works, just in memory.
     */
    private val pendingAddStore: ShoppingPendingAddStore? = null,
    /** Client-side id for a new item (sent with the POST so a retry is idempotent server-side). */
    private val newItemId: () -> String = { UUID.randomUUID().toString() },
) : ViewModel() {

    private val _uiState = MutableStateFlow(ShoppingUiState(isLoading = true))
    val uiState: StateFlow<ShoppingUiState> = _uiState.asStateFlow()

    /**
     * Source of truth for the durable queue; the UI only mirrors its key set via [pendingIds].
     * Starts empty and is seeded from [pendingStore] off-main in [init] (the prefs read blocks, so
     * it must not run on the main thread). Live toggles win over the restore — see [restored].
     */
    private var queue = PendingQueue()

    /**
     * Offline add queue, oldest first: items added while the POST could not land. Shown optimistically
     * (with the pending marker) and sent by [flush] before the queued check-offs, so a check on a
     * not-yet-created item never races its own create.
     */
    private var adds: List<PendingAdd> = emptyList()

    /** Serializes durable writes of [adds], like [persistMutex] for the check queue. */
    private val persistAddsMutex = Mutex()

    /** Serializes flush passes so two triggers can't double-send the same entry. */
    private val flushMutex = Mutex()

    /**
     * Serializes the off-main durable writes so two saves can't reorder and persist a stale
     * snapshot of the queue. Each mutation captures its snapshot synchronously before launching.
     */
    private val persistMutex = Mutex()

    /**
     * Serializes the auto-create-default-list path ([ensureDefaultList]). Without it, two quick adds
     * (Enter-Enter) or a partner's WS `ListCreated` arriving mid-add both pass the "does a list
     * exist?" re-check before either [ShoppingRepository.createList] completes → two "Einkaufsliste"
     * lists with distinct ids (items split across tabs). The lock makes the check-then-create atomic:
     * the first caller creates the list, later waiters re-read state under the lock and reuse it.
     */
    private val ensureListMutex = Mutex()

    /**
     * Single-flight guard for the **user-named** create path ([createList]). A double-tap on "Neue
     * Liste"/"Erstellen" (or two quick submits — the sheet isn't disabled in-flight) otherwise fires
     * [createList] twice → two lists (#191). Unlike [ensureListMutex], this must NOT dedup by reusing
     * an existing list: a user may legitimately want a second, even same-named list. So it only
     * collapses one rapid *burst* — a concurrent second call is dropped while the first is in flight;
     * a *sequential* second call (after the first resolved, a separate user action) still creates.
     */
    private var isCreatingList = false

    /**
     * Completes once the previous session's queue has been loaded and merged. [flush] awaits it, so
     * a flush trigger that fires during the async restore re-PUTs the restored entries instead of
     * racing an empty queue.
     */
    private val restored = CompletableDeferred<Unit>()

    /** Periodic backstop loop; runs only while the queue is non-empty, restarted on enqueue. */
    private var backstopJob: Job? = null

    /**
     * True once a fetch (reload / background sync) has successfully applied server data (#517). The
     * durable-cache restore checks this so it never stale-clobbers live server data that already
     * landed, and [reload] uses it to decide whether a failed refresh should surface a blocking
     * error (only when there is nothing to show anyway). Single-threaded (viewModelScope = Main).
     */
    private var hasServerData = false

    init {
        load() // reload() scopes categories + suggestions to the active list once lists are in (#412)
        loadTemplates()
        observeWebSocket()
        observeConnectivity(networkAvailable)
        restoreAndMirrorSnapshot()
        // Restore the persisted list/tile view choice off-main (#446). A toggle made before this IO
        // read completes wins — don't clobber the user's live choice with the stale persisted value.
        viewPrefs?.let { prefs ->
            viewModelScope.launch {
                val tiles = prefs.loadTileView()
                if (!viewChosenByUser) _uiState.update { it.copy(tileView = tiles) }
            }
        }
        // Restore the previous session's queue off-main, then drain it. A toggle made before this
        // finishes already lives in `queue`; we merge the restored entries *under* it so a live
        // toggle (newer) is never clobbered, then flush + arm the backstop.
        viewModelScope.launch {
            val persistedAdds = pendingAddStore?.load().orEmpty()
            if (persistedAdds.isNotEmpty()) {
                // Adds made during the restore are newer → keep them after the restored ones.
                adds = persistedAdds.filter { p -> adds.none { it.id == p.id } } + adds
                _uiState.update { s ->
                    val missing = persistedAdds.filter { p -> s.items.none { it.id == p.id } }.map { it.toOptimisticItem() }
                    s.copy(items = missing + s.items)
                }
                persistAddsAndReflect()
            }
            val persisted = pendingStore.load()
            if (persisted.isNotEmpty()) {
                queue = PendingQueue(persisted + queue.entries) // live (later) entries override restored
                // Persist + reflect the authoritative merged set (a toggle during restore may have
                // written only itself); serialized via persistMutex so it lands last.
                persistAndReflect()
            }
            restored.complete(Unit)
            flush()
            ensureBackstop()
        }
    }

    fun load() {
        viewModelScope.launch { reload() }
    }

    /**
     * Offline read-cache (#517). First seed the last-known lists + items from disk so a cold start
     * with no connection shows the previous screen instead of nothing; then mirror every subsequent
     * change back so the cache always reflects what the user last saw (optimistic edits included).
     *
     * Ordering matters: the seed runs the disk read *before* the mirror collector starts, so the
     * collector can never persist the pre-restore empty frame over a good cache. The seed only fills
     * fields that are still empty and bails if a fetch already won ([hasServerData]) — a slow disk
     * read must not clobber fresh server data. Restoring content clears any refresh error: offline we
     * deliberately "show the old state" silently; the reconnect/backstop resync restores correctness.
     */
    private fun restoreAndMirrorSnapshot() {
        val store = snapshotStore ?: return
        viewModelScope.launch {
            val cached = store.load()
            if (cached != null && !hasServerData && (cached.lists.isNotEmpty() || cached.items.isNotEmpty())) {
                _uiState.update { s ->
                    if (hasServerData) s
                    else s.copy(
                        lists = s.lists.ifEmpty { cached.lists },
                        // Before any server data, s.items can only hold optimistic local rows (a
                        // restored offline add) — merge the cache under them rather than skipping it.
                        items = s.items + cached.items.filter { c -> s.items.none { it.id == c.id } },
                        isLoading = false,
                        error = null,
                    )
                }
            }
            // Persist on every distinct lists/items change from here on. Starting the collector only
            // after the seed read guarantees we never overwrite the cache with the initial empty state.
            uiState
                .map { it.lists to it.items }
                .distinctUntilChanged()
                .collect { (lists, items) -> store.save(ShoppingSnapshot(lists = lists, items = items)) }
        }
    }

    /**
     * Pull-to-refresh entry point (#269). Suspends until lists + items are refetched so the UI's
     * refresh indicator can spin for the duration. Routes through [syncFromServer] (not [reload]) so
     * a still-pending offline check-off is not clobbered by the server's older state, and surfaces a
     * fetch error since it's user-triggered.
     */
    suspend fun refresh() = syncFromServer(surfaceError = true)

    /**
     * Silent background re-sync of lists + items (#269). Fires on every WS (re)connect (alongside the
     * queue [flush], see [observeWebSocket]) and on app/screen resume ([ensureConnected]). An item or
     * list created/edited/deleted on the web or another device while our socket was dead (Doze /
     * mobile-network change / backend restart) sends an item/list frame we never receive — the queue
     * flush alone only re-PUTs our own pending check-offs, it does not pull in a partner's changes, so
     * without this the list stays stale until logout/login.
     *
     * Each fetched item is merged through the same pending-aware rule as [upsertItemFromServer]: a
     * still-queued local check intent wins over the server's `checked`/`checkedAt` (the server may not
     * yet have our in-flight PUT), every other field takes the server value. Items removed on the
     * server drop out; queued checks for them are pruned. Never flips `isLoading`; on a transient
     * failure existing state is kept (the next trigger retries) unless [surfaceError] (pull-to-refresh).
     */
    private suspend fun syncFromServer(surfaceError: Boolean = false) {
        val listsResult = repository.getLists()
        val itemsResult = repository.getItems()
        val error = listsResult.exceptionOrNull()?.let(errorText) ?: itemsResult.exceptionOrNull()?.let(errorText)
        if (error != null) {
            noteFailure(listsResult.exceptionOrNull() ?: itemsResult.exceptionOrNull())
            if (surfaceError) _uiState.update { it.copy(error = error) }
            return
        }
        markReachable()
        hasServerData = true // a successful fetch landed → the durable-cache seed must not clobber it (#517)
        val serverItems = itemsResult.getOrDefault(emptyList())
        // A queued add the server already has (its POST landed but the response was lost) is done.
        val landedAdds = adds.filter { a -> serverItems.any { it.id == a.id } }.map { it.id }
        if (landedAdds.isNotEmpty()) dequeueAdds(landedAdds)
        _uiState.update { state ->
            val merged = serverItems.map { server ->
                // A pending local check wins over the server's checked state (see upsertItemFromServer).
                val local = state.items.firstOrNull { it.id == server.id }
                if (local != null && server.id in queue) server.copy(checked = local.checked, checkedAt = local.checkedAt)
                else server
            }
            state.copy(
                lists = listsResult.getOrDefault(state.lists),
                items = keepPendingAdds(merged, state.items),
                error = if (surfaceError) null else state.error,
            )
        }
        // Prune queued checks for items the server no longer has (deleted elsewhere) — they can never
        // land. Compare against the freshly fetched ids, not stale local state.
        val goneIds = queue.entries.keys.filter { id -> serverItems.none { it.id == id } }
        if (goneIds.isNotEmpty()) dequeueAll(goneIds)
        // Re-scope the grouping catalog too (#412): a partner may have edited categories or flipped a
        // list's own-categories while our socket was dead (missed the CategoryChanged/ListUpdated frame).
        loadCategories()
        migrateListlessItems()
    }

    /** Refetch lists + items into the UI state (the body of [load]); awaited by callers that need
     *  the snapshot in place before they act, e.g. the delete-failure resync. */
    private suspend fun reload() {
        _uiState.update { it.copy(isLoading = true, error = null) }
        val lists = repository.getLists()
        val items = repository.getItems()
        val error = lists.exceptionOrNull()?.let(errorText) ?: items.exceptionOrNull()?.let(errorText)
        if (error == null) {
            hasServerData = true
            markReachable()
        } else {
            noteFailure(lists.exceptionOrNull() ?: items.exceptionOrNull())
        }
        _uiState.update { state ->
            val nextLists = lists.getOrDefault(state.lists)
            val nextItems = items.getOrNull()?.let { keepPendingAdds(it, state.items) } ?: state.items
            state.copy(
                lists = nextLists,
                items = nextItems,
                isLoading = false,
                // Keep `error` set only when there is nothing to show anyway. With cached (#517) or
                // prior data already on screen, a failed background refresh leaves the old state in
                // place with no error — the reconnect/backstop resync restores correctness. (The
                // shopping screen doesn't render `error` today; this keeps the state coherent for the
                // tests and for whenever an error surface is added, mirroring syncFromServer.)
                error = error?.takeIf { nextLists.isEmpty() && nextItems.isEmpty() },
            )
        }
        // lists are now in state → scope the grouping catalog + suggestions to the active list (#412)
        loadCategories()
        loadSuggestions()
        migrateListlessItems()
    }

    /**
     * Lists-first parity with the web (#181): Android must never *leave* list-less shopping items
     * around. Newly added items already get a list (see [addItem]); this best-effort sweep adopts any
     * pre-existing list-less rows (created before this change, or by an older client) into the first
     * list via PUT `listId`. The optimistic local move keeps them visible meanwhile; the safety-net
     * `listId == null` surfacing in [ShoppingUiState.visibleItems] catches anything a failed PUT
     * leaves behind, so a migration miss is never lost.
     */
    private suspend fun migrateListlessItems() {
        val state = _uiState.value
        val targetId = state.lists.firstOrNull()?.id ?: return // no list yet → nothing to adopt into
        // A not-yet-created offline add isn't a server row yet — its own flush files it into a list.
        val orphans = state.items.filter { it.listId == null && adds.none { a -> a.id == it.id } }
        if (orphans.isEmpty()) return
        for (orphan in orphans) {
            repository.updateItem(orphan.id, UpdateShoppingItemRequest(listId = targetId))
                .onSuccess { updated ->
                    // Apply the server row, but let a still-pending local check intent win for the
                    // checked/checkedAt fields (the user may have toggled this item mid-migration) —
                    // same rule as the WS echo handling in upsertItemFromServer.
                    _uiState.update { s ->
                        s.copy(items = s.items.map { local ->
                            if (local.id != updated.id) local
                            else if (updated.id in queue) updated.copy(checked = local.checked, checkedAt = local.checkedAt)
                            else updated
                        })
                    }
                }
            // On failure leave the row list-less; the visibleItems safety net keeps it reachable and
            // the next reload retries. No error surfaced — this is background housekeeping.
        }
    }

    fun selectList(id: String?) {
        _uiState.update { it.copy(activeListId = id) }
        // The active list changed → its category scope may differ (#412); refetch grouping + suggestions.
        loadCategories()
        loadSuggestions()
    }

    /**
     * Toggle whether the active list uses its OWN category set instead of the shared catalog (#412).
     * Optimistic; on success refetch the scoped categories so the grouping updates at once. Either way
     * non-destructive — the backend keeps a list's custom categories when reverting.
     */
    fun toggleOwnCategories(next: Boolean) {
        val list = _uiState.value.activeList ?: return
        _uiState.update { s -> s.copy(lists = s.lists.map { if (it.id == list.id) it.copy(ownCategories = next) else it }) }
        viewModelScope.launch {
            repository.updateList(list.id, UpdateShoppingListRequest(ownCategories = next))
                .onSuccess { updated ->
                    upsertList(updated)
                    loadCategories()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = errorText(e)) }
                    syncFromServer()
                }
        }
    }

    // --- Per-list category management (#412), for the "Kategorien verwalten" sheet -----------------
    // Scoped to the active list's OWN set (its custom rows; the shared „Sonstiges" is managed
    // household-wide under Settings and stays out of this editor). Mutations refetch the sheet's list
    // AND the grouping catalog so the shopping view updates at once.

    /**
     * Open the "Kategorien verwalten" sheet (#538): flag it open (arms the WS live-refresh gate) and
     * load the active list's own categories + rules. The screen keeps the sheet visible while
     * [ShoppingUiState.manageSheetOpen] is true.
     */
    fun openManageSheet() {
        _uiState.update { it.copy(manageSheetOpen = true) }
        loadManageCategories()
        loadManageRules()
    }

    /**
     * Dismiss the sheet (#538): clear the flag and drop [ShoppingUiState.manageCategories]/[manageRules]
     * so a later WS event can't reload dead state, and the next open starts clean (no stale flash from
     * the previous list while the reload is in flight).
     */
    fun closeManageSheet() {
        _uiState.update { it.copy(manageSheetOpen = false, manageCategories = emptyList(), manageRules = emptyList()) }
    }

    /** Fetch the active list's own categories into [ShoppingUiState.manageCategories] (sheet open). */
    fun loadManageCategories() {
        val listId = _uiState.value.activeList?.id ?: return
        viewModelScope.launch {
            repository.getCategories(listId).onSuccess { cats ->
                _uiState.update { it.copy(manageCategories = cats.filter { c -> c.listId == listId }) }
            }
        }
    }

    /** Create (key == null) or rename/re-emoji (key set) a category in the active list's own set. */
    fun saveManageCategory(key: String?, label: String, emoji: String) {
        if (label.isBlank()) return
        val listId = _uiState.value.activeList?.id ?: return
        val safeEmoji = emoji.trim().ifBlank { DEFAULT_ITEM_ICON }
        viewModelScope.launch {
            val result = if (key != null) {
                repository.updateCategory(key, UpdateShoppingCategoryRequest(label = label.trim(), emoji = safeEmoji))
            } else {
                repository.createCategory(label = label.trim(), emoji = safeEmoji, listId = listId)
            }
            result.onSuccess { afterManageChange() }.onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    fun deleteManageCategory(key: String) {
        viewModelScope.launch {
            repository.deleteCategory(key)
                .onSuccess { afterManageChange() }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    /** Reorder within the active list's own set by swapping sortOrder with the neighbour (PUT both). */
    fun moveManageCategory(index: Int, dir: Int) {
        val cats = _uiState.value.manageCategories
        val a = cats.getOrNull(index) ?: return
        val b = cats.getOrNull(index + dir) ?: return
        viewModelScope.launch {
            val ra = repository.updateCategory(a.key, UpdateShoppingCategoryRequest(sortOrder = b.sortOrder))
            val rb = repository.updateCategory(b.key, UpdateShoppingCategoryRequest(sortOrder = a.sortOrder))
            val error = ra.exceptionOrNull()?.let(errorText) ?: rb.exceptionOrNull()?.let(errorText)
            if (error != null) _uiState.update { it.copy(error = error) }
            afterManageChange()
        }
    }

    /** Refetch the sheet's own-category list and the grouping catalog after a per-list category edit. */
    private fun afterManageChange() {
        loadManageCategories()
        loadCategories()
    }

    // ---- Per-list auto-resolve rules (#501): the manage sheet's own-rules editor ------------------

    /** Fetch the active list's own auto-resolve rules into [ShoppingUiState.manageRules] (sheet open). */
    fun loadManageRules() {
        val listId = _uiState.value.activeList?.id ?: return
        viewModelScope.launch {
            repository.getCategoryRules(listId).onSuccess { rules ->
                _uiState.update { it.copy(manageRules = rules) }
            }
        }
    }

    /**
     * Create or update a rule in the active list's own dictionary. [originalName] (when it differs from
     * [displayName]) is the pre-rename key to drop, mirroring the web upsert-then-cleanup (the upsert is
     * keyed by the normalized name, so a rename leaves a stale row otherwise).
     */
    fun saveManageRule(originalName: String?, displayName: String, category: String, icon: String?) {
        if (displayName.isBlank() || category.isBlank()) return
        val listId = _uiState.value.activeList?.id ?: return
        viewModelScope.launch {
            repository.upsertCategoryRule(displayName = displayName.trim(), category = category, icon = icon?.trim()?.ifBlank { null }, listId = listId)
                .onSuccess {
                    if (originalName != null && !originalName.trim().equals(displayName.trim(), ignoreCase = true)) {
                        repository.deleteCategoryRule(originalName, listId)
                    }
                    loadManageRules()
                }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    fun deleteManageRule(displayName: String) {
        val listId = _uiState.value.activeList?.id ?: return
        viewModelScope.launch {
            repository.deleteCategoryRule(displayName, listId)
                .onSuccess { loadManageRules() }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    /** Set once the user toggles the view, so the async prefs restore can't clobber their choice. */
    private var viewChosenByUser = false

    /** Switch list/tile view and persist the choice (#446). */
    fun setTileView(tiles: Boolean) {
        viewChosenByUser = true
        _uiState.update { it.copy(tileView = tiles) }
        viewPrefs?.let { prefs -> viewModelScope.launch { prefs.saveTileView(tiles) } }
    }

    /**
     * Add an item — offline-safe. The item appears at once (optimistic, with the pending marker) and is
     * recorded in the durable add queue; [flush] sends the POST with a client-generated id. If the
     * server can't be reached (VPN/Tailscale off, dead zone) the item stays queued and is retried on
     * WS reconnect, network-available, the periodic backstop or a manual retry — never silently lost.
     * The client id makes the retry idempotent server-side, so a lost response can't duplicate it.
     *
     * Lists-first like the web (#181): an item always belongs to a list. With no list yet the add is
     * queued list-less and the flush auto-creates the neutral default list first.
     */
    fun addItem(name: String) {
        if (name.isBlank()) return
        // Split a leading "<qty> <unit>" off the typed name (#447): "200 g Mehl" → "Mehl" + "200 g".
        // requireUnit so a bare leading number ("3 Musketiere") is not torn apart on persist.
        val parts = ShoppingQuantity.splitQuantity(name.trim(), requireUnit = true)
        val add = PendingAdd(
            id = newItemId(),
            name = parts.title,
            quantity = parts.detail,
            listId = _uiState.value.activeList?.id,
            createdAt = clock.nowIso(),
        )
        upsertItem(add.toOptimisticItem())
        adds = adds + add
        persistAddsAndReflect()
        ensureBackstop()
        flush()
    }

    /**
     * Save item-detail edits (#447): name, free-text quantity, note. Sends "" to clear quantity/note
     * (backend: null = unchanged, "" = clear). [icon] is the manual svg-basename override (#508): a
     * chosen basename, or null when unchanged (backend: blank = unchanged). Optimistic from the
     * returned DTO; resync on failure.
     */
    fun updateItemDetails(item: ShoppingItemDto, name: String, quantity: String, note: String, icon: String?) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        if (adds.any { it.id == item.id }) {
            // Not on the server yet: fold name + quantity into the queued create instead of a PUT that
            // would 404. (Note/icon can only be set once the item exists.)
            val q = quantity.trim().ifBlank { null }
            adds = adds.map { if (it.id == item.id) it.copy(name = trimmed, quantity = q) else it }
            persistAddsAndReflect()
            _uiState.update { s -> s.copy(items = s.items.map { if (it.id == item.id) it.copy(name = trimmed, quantity = q) else it }) }
            return
        }
        viewModelScope.launch {
            repository.updateItem(
                item.id,
                UpdateShoppingItemRequest(name = trimmed, quantity = quantity.trim(), note = note.trim(), icon = icon),
            )
                .onSuccess { upsertItem(it) }
                .onFailure { e ->
                    _uiState.update { it.copy(error = errorText(e)) }
                    syncFromServer()
                }
        }
    }

    /** Preload the "most used" autocomplete suggestions (#389), scoped to the active list's category
     *  set (#412). Non-fatal — empty just shows none. */
    private fun loadSuggestions() {
        viewModelScope.launch {
            repository.getSuggestions(_uiState.value.activeList?.id)
                .onSuccess { s -> _uiState.update { it.copy(suggestions = s) } }
        }
    }

    /**
     * Fetch the category catalog into [ShoppingUiState.categories]; called after a (re)load, on list
     * switch, and on every shopping WS `CategoryChanged` event. Scoped to the active list (#412): a
     * list with its own categories groups by its set (custom + shared „Sonstiges"), every other list by
     * the shared household catalog (#411). Non-fatal: on failure the state keeps its current catalog
     * (the [BUILTIN_CATEGORIES] fallback on first load), so grouping/the move-menu still work offline.
     */
    private fun loadCategories() {
        viewModelScope.launch {
            repository.getCategories(_uiState.value.activeList?.id).onSuccess { cats ->
                _uiState.update { it.copy(categories = cats.map { c -> c.toGrocery() }) }
            }
        }
    }

    /**
     * Reassign an item's category via the "In Kategorie verschieben" menu (#389). Optimistic; the
     * backend also remembers the choice for future adds of that name. On failure, resync from server.
     */
    fun moveItemCategory(item: ShoppingItemDto, category: String) {
        if (item.category == category) return
        if (adds.any { it.id == item.id }) return // not created yet; the server resolves its category on create
        _uiState.update { s -> s.copy(items = s.items.map { if (it.id == item.id) it.copy(category = category) else it }) }
        viewModelScope.launch {
            repository.updateItem(item.id, UpdateShoppingItemRequest(category = category))
                .onSuccess { upsertItem(it) }
                .onFailure { e ->
                    _uiState.update { it.copy(error = errorText(e)) }
                    syncFromServer()
                }
        }
    }

    /**
     * Ensure at least one shopping list exists and return the id to file a new item/batch under.
     * Used by [addItem] and [addIngredients] when content is added before any list exists (#181).
     * Returns the active/first list's id if one already appeared (e.g. a partner created one over WS),
     * otherwise creates the neutral default list. Returns null only if creation fails — the caller
     * then surfaces the error and skips the add rather than falling back to a list-less item.
     *
     * Serialized via [ensureListMutex] so concurrent adds (Enter-Enter) or a racing WS `ListCreated`
     * create at most ONE default list: the lock-free fast path covers the common "a list exists"
     * case, and the slow path re-reads state *inside* the lock before creating, so later waiters reuse
     * the first caller's list instead of creating a second one.
     */
    private suspend fun ensureDefaultList(): String? {
        // Fast path: a list already exists, no need to serialize.
        _uiState.value.activeList?.id?.let { return it }
        return ensureListMutex.withLock {
            // Re-read under the lock: a list may have appeared while we waited (a prior waiter created
            // the default, or a partner's WS `ListCreated` landed) — reuse it, don't create a second.
            _uiState.value.activeList?.id?.let { return@withLock it }
            repository.createList(DEFAULT_LIST_NAME)
                .onSuccess { list ->
                    _uiState.update { s ->
                        val lists = if (s.lists.any { it.id == list.id }) s.lists else s.lists + list
                        s.copy(lists = lists, activeListId = list.id)
                    }
                }
                .onFailure { e ->
                    noteFailure(e)
                    // Offline is expected here (the add stays queued) — no error, the banner says it.
                    if (!isServerUnreachable(e)) _uiState.update { it.copy(error = errorText(e)) }
                }
                .getOrNull()?.id
        }
    }

    /**
     * Toggle a check-off optimistically and queue it for delivery. The queue (not an inline call)
     * does the network work, so a tap in a dead zone is remembered and retried instead of lost —
     * the item just shows a "not synced" marker until it lands. `checkedAt` is set locally too, so
     * the "Im Wagen" ordering is correct immediately.
     */
    fun toggleChecked(item: ShoppingItemDto) {
        val next = !item.checked
        val at = clock.nowMillis()
        val checkedAt = if (next) clock.nowIso() else null
        _uiState.update { s ->
            s.copy(items = s.items.map { if (it.id == item.id) it.copy(checked = next, checkedAt = checkedAt) else it })
        }
        enqueue(item.id, PendingCheck(checked = next, at = at))
        flush()
    }

    fun deleteItem(id: String) {
        // A queued check for an item we're deleting can never land — drop it.
        dequeue(id)
        if (adds.any { it.id == id }) {
            // Never reached the server (as far as we know): drop the queued create and the row. A
            // best-effort DELETE covers the rare case where the POST landed but its response was lost.
            dequeueAdds(listOf(id))
            _uiState.update { s -> s.copy(items = s.items.filter { it.id != id }) }
            viewModelScope.launch { repository.deleteItem(id) }
            return
        }
        viewModelScope.launch {
            repository.deleteItem(id)
                .onSuccess { _uiState.update { s -> s.copy(items = s.items.filter { it.id != id }) } }
                .onFailure { e ->
                    // The check-off intent was already dropped above; if the delete itself fails the
                    // item is still on the server (and now un-queued), so a naive failure would leave
                    // the row shown-and-checked locally with no pending marker → silent divergence.
                    // Resync from the server like the web does (ShoppingView.handleDelete), then
                    // surface the error (after the reload, which clears it, so it survives).
                    reload()
                    _uiState.update { it.copy(error = errorText(e)) }
                }
        }
    }

    /** Remove all checked ("Im Wagen") items from the active list. */
    fun clearChecked() {
        val checked = _uiState.value.visibleItems.filter { it.checked }
        checked.forEach { deleteItem(it.id) }
    }

    /**
     * Push the chosen (already serving-scaled) recipe ingredients onto [listId] via the batch
     * endpoint, which formats each as a "200 g Mehl" label and merges quantities into matching
     * items already on the list. Reports how many were freshly added vs. merged via [onResult].
     *
     * Lists-first (#181): batch-add must never create list-less items either. When no explicit
     * [listId] and no active list exists, route through [ensureDefaultList] (same serialized
     * auto-create as [addItem]); if that create fails, surface the error and skip rather than
     * batch-adding with a null list.
     */
    fun addIngredients(
        listId: String?,
        lines: List<ShoppingLineInput>,
        onResult: (added: Int, merged: Int) -> Unit = { _, _ -> },
    ) {
        if (lines.isEmpty()) {
            onResult(0, 0)
            return
        }
        viewModelScope.launch {
            val targetId = listId ?: _uiState.value.activeList?.id ?: ensureDefaultList()
            if (targetId == null) {
                // List creation failed (error already surfaced by ensureDefaultList) → skip the add
                // rather than producing list-less items.
                onResult(0, 0)
                return@launch
            }
            repository.batchAdd(targetId, lines)
                .onSuccess { resp ->
                    resp.items.forEach { upsertItem(it) }
                    onResult(resp.added, resp.merged)
                }
                .onFailure { e ->
                    _uiState.update { it.copy(error = errorText(e)) }
                    onResult(0, 0)
                }
        }
    }

    // --- Templates (named standard lists, #215) ------------------------------------------------

    /** Refetch the saved templates into the UI state (init + every template WS event). */
    fun loadTemplates() {
        viewModelScope.launch {
            repository.getTemplates().onSuccess { templates ->
                _uiState.update { it.copy(templates = templates) }
            }
            // A templates fetch failure is non-fatal background data — don't clobber the item error.
        }
    }

    /**
     * Apply a template by batch-adding the chosen item names to the active list (or [listId]).
     * Reuses the exact recipe→shopping path ([addIngredients] → `batchAdd`): each name becomes a
     * [ShoppingLineInput] with no amount/unit, so quantities merge into matching existing items and
     * the result counts (added/merged) come back the same way. [names] is the user's checkbox
     * selection (default: all of the template's items).
     */
    fun applyTemplate(
        names: List<String>,
        listId: String? = null,
        onResult: (added: Int, merged: Int) -> Unit = { _, _ -> },
    ) = addIngredients(listId, names.map { ShoppingLineInput(name = it) }, onResult)

    /** Create a new template. Blank name no-ops (the sheet also disables the button). */
    fun createTemplate(name: String, itemNames: List<String>, onDone: () -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.createTemplate(name, itemNames)
                .onSuccess { template ->
                    upsertTemplate(template)
                    onDone()
                }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    /** Rename + replace the item set of an existing template. */
    fun updateTemplate(id: String, name: String, itemNames: List<String>, onDone: () -> Unit = {}) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.updateTemplate(id, name, itemNames)
                .onSuccess { template ->
                    upsertTemplate(template)
                    onDone()
                }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    fun deleteTemplate(id: String, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repository.deleteTemplate(id)
                .onSuccess {
                    _uiState.update { s -> s.copy(templates = s.templates.filter { it.id != id }) }
                    onDone()
                }
                .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
        }
    }

    private fun upsertTemplate(template: ShoppingTemplateDto) {
        _uiState.update { s ->
            val templates = if (s.templates.any { it.id == template.id }) {
                s.templates.map { if (it.id == template.id) template else it }
            } else {
                s.templates + template
            }
            s.copy(templates = templates)
        }
    }

    /**
     * Create a user-named list. Guarded by [isCreatingList] single-flight so a double-tap on the
     * confirm (or two quick submits) creates only ONE list (#191) — the second concurrent call is
     * ignored while the first is in flight. A deliberate *second* list via a later, separate action
     * still works: the flag is cleared once the first create resolves, so a sequential call proceeds.
     * The flag is set synchronously (before `launch`) so an immediate re-entry on the same frame sees
     * it, and reset in `finally` so a failed create never wedges the path shut.
     */
    fun createList(name: String) {
        if (name.isBlank()) return
        if (isCreatingList) return // a create from this user intent is already in flight — ignore the double-tap
        isCreatingList = true
        viewModelScope.launch {
            try {
                repository.createList(name.trim())
                    .onSuccess { list ->
                        _uiState.update { s ->
                            val lists = if (s.lists.any { it.id == list.id }) s.lists else s.lists + list
                            s.copy(lists = lists, activeListId = list.id)
                        }
                        // new list is now active → scope grouping + suggestions to it (#412)
                        loadCategories()
                        loadSuggestions()
                    }
                    .onFailure { e -> _uiState.update { it.copy(error = errorText(e)) } }
            } finally {
                isCreatingList = false
            }
        }
    }

    fun clearError() = _uiState.update { it.copy(error = null) }

    /** Manual "retry now" from the sync/connection banner: reconnect, flush both queues, resync. */
    fun retryPending() = ensureConnected()

    // --- Offline check-off queue ---------------------------------------------------------------

    private fun enqueue(id: String, check: PendingCheck) {
        queue = queue.enqueue(id, check)
        persistAndReflect()
        ensureBackstop()
    }

    private fun dequeue(id: String) {
        val next = queue.dequeue(id)
        if (next !== queue) {
            queue = next
            persistAndReflect()
        }
    }

    private fun dequeueAll(ids: Collection<String>) {
        val next = queue.dequeueAll(ids)
        if (next !== queue) {
            queue = next
            persistAndReflect()
        }
    }

    /**
     * Mirror the queue's key set into the UI (synchronous, so the marker/banner update on the same
     * frame as the optimistic item change) and persist the queue off-main. The snapshot is captured
     * here, before launching, and writes are serialized by [persistMutex] so concurrent mutations
     * can't reorder and leave a stale map on disk.
     */
    private fun persistAndReflect() {
        val snapshot = queue.entries
        _uiState.update { it.copy(pendingIds = snapshot.keys) }
        viewModelScope.launch {
            persistMutex.withLock { pendingStore.save(snapshot) }
        }
    }

    /**
     * Drain the queue. Each entry's PUT is kept-and-retried on a transport reject (offline) or a
     * transient 5xx — both are the "silently lost check-off" this exists to prevent. A success or a
     * terminal 4xx (e.g. 404, item already gone) drops the entry, but not if it was re-toggled
     * meanwhile (a newer `at` survives). One pass at a time, guarded by [flushMutex].
     */
    private fun flush() {
        viewModelScope.launch {
            // Wait for the previous session's queue to be restored, so a trigger that fires during
            // the async restore re-PUTs those entries instead of racing an empty queue.
            restored.await()
            if (!flushMutex.tryLock()) return@launch
            try {
                // Repeat while an add arrived during the pass (its own flush() lost the tryLock), so it
                // goes out now instead of waiting for the backstop.
                do {
                    val addsOk = flushAdds()
                    if (!addsOk && _uiState.value.serverUnreachable) break // nothing will get through
                    flushChecks()
                } while (addsOk && adds.isNotEmpty())
            } finally {
                flushMutex.unlock()
            }
        }
    }

    /**
     * Send the queued check-offs. Checks on items whose create is still queued wait for it (a PUT
     * would 404); every other check goes out even if one add is stuck on a 5xx.
     */
    private suspend fun flushChecks() {
        // Re-pick entries until every one present was attempted once, so a toggle enqueued
        // while this pass runs (its own flush() lost the tryLock) is still sent now.
        val attempted = mutableSetOf<String>()
        while (true) {
            val (id, intent) = queue.entries.entries
                .firstOrNull { e -> e.key !in attempted && adds.none { it.id == e.key } }?.toPair() ?: break
            attempted += id
            val result = repository.updateItem(id, UpdateShoppingItemRequest(checked = intent.checked))
            val updated = result.getOrNull()
            if (updated != null) {
                markReachable()
                // Don't let a now-stale response overwrite a newer toggle made while in flight:
                // the optimistic state already reflects the newer intent.
                if (queue[id] == intent) {
                    _uiState.update { s ->
                        s.copy(items = s.items.map { if (it.id == updated.id) updated else it })
                    }
                }
                dequeueIfUnchanged(id, intent)
            } else {
                val e = result.exceptionOrNull() ?: RuntimeException()
                noteFailure(e)
                when (classifyFlush(e)) {
                    FlushDecision.KEEP_RETRY -> break // offline / transient — stop, retry later
                    FlushDecision.DROP_TERMINAL -> dequeueIfUnchanged(id, intent)
                }
            }
        }
    }

    /**
     * Send the queued adds, oldest first. Returns false when the pass must stop (server unreachable or
     * transient failure) — the entries stay queued for the next trigger. A terminal 4xx whose target
     * list was deleted meanwhile re-files the add into the first remaining (or a new default) list
     * instead of losing it; any other terminal 4xx drops it and surfaces the error.
     */
    private suspend fun flushAdds(): Boolean {
        val attempted = mutableSetOf<String>()
        val refiled = mutableSetOf<String>()
        while (true) {
            val add = adds.firstOrNull { it.id !in attempted } ?: return true
            attempted += add.id
            val listId = add.listId ?: ensureDefaultList()?.also { resolved ->
                // Pin the resolved list so a retry files it into the same one.
                adds = adds.map { if (it.id == add.id) it.copy(listId = resolved) else it }
                persistAddsAndReflect()
            } ?: return false
            val result = repository.createItem(add.name, listId, add.quantity, add.id)
            val created = result.getOrNull()
            if (created != null) {
                markReachable()
                val current = adds.firstOrNull { it.id == add.id }
                if (current == null) {
                    // Deleted while the POST was in flight: its DELETE may have hit the server first
                    // (404), so delete again now that the item exists — don't resurrect the row.
                    repository.deleteItem(created.id)
                    continue
                }
                dequeueAdds(listOf(add.id))
                // An older backend ignores the client id and mints its own: drop the optimistic row
                // so the item isn't shown twice.
                if (created.id != add.id) _uiState.update { s -> s.copy(items = s.items.filter { it.id != add.id }) }
                if (current.name != add.name || current.quantity != add.quantity) {
                    // Edited while the POST was in flight: keep the edit locally and send it as a PUT.
                    upsertItemFromServer(created.copy(name = current.name, quantity = current.quantity))
                    repository.updateItem(
                        created.id,
                        UpdateShoppingItemRequest(name = current.name, quantity = current.quantity.orEmpty()),
                    ).onSuccess { upsertItemFromServer(it) }
                } else {
                    // Same id as the optimistic row → replaced in place, no duplicate. A check toggled
                    // while it was pending keeps winning (upsertItemFromServer).
                    upsertItemFromServer(created)
                }
                continue
            }
            val e = result.exceptionOrNull() ?: RuntimeException()
            noteFailure(e)
            when (classifyFlush(e)) {
                FlushDecision.KEEP_RETRY -> return false
                FlushDecision.DROP_TERMINAL -> {
                    // Most likely cause: the target list was deleted while we were offline (missed
                    // ListDeleted frame). Check, and if so re-file into another list and retry once.
                    val lists = repository.getLists().getOrNull()
                    if (add.id !in refiled && lists != null && lists.none { it.id == listId }) {
                        _uiState.update { s -> s.copy(lists = lists) }
                        refileAdds(listOf(add.id))
                        refiled += add.id
                        attempted -= add.id
                        continue
                    }
                    dequeueAdds(listOf(add.id))
                    dequeue(add.id)
                    _uiState.update { s -> s.copy(items = s.items.filter { it.id != add.id }, error = errorText(e)) }
                }
            }
        }
    }

    /**
     * Detach queued adds from their (deleted) list: listId = null, so the next flush files them into
     * the active/first list (or a new default list). The rows stay visible via the list-less safety net.
     */
    private fun refileAdds(ids: Collection<String>) {
        if (ids.isEmpty()) return
        adds = adds.map { if (it.id in ids) it.copy(listId = null) else it }
        persistAddsAndReflect()
        _uiState.update { s -> s.copy(items = s.items.map { if (it.id in ids) it.copy(listId = null) else it }) }
    }

    private fun dequeueAdds(ids: Collection<String>) {
        val next = adds.filter { it.id !in ids }
        if (next.size != adds.size) {
            adds = next
            persistAddsAndReflect()
        }
    }

    /** Mirror the add queue's ids into the UI and persist it off-main (serialized, snapshot first). */
    private fun persistAddsAndReflect() {
        val snapshot = adds
        _uiState.update { it.copy(pendingAddIds = snapshot.map { a -> a.id }.toSet()) }
        val store = pendingAddStore ?: return
        viewModelScope.launch { persistAddsMutex.withLock { store.save(snapshot) } }
    }

    /** Server rows plus any still-queued offline adds from [local] the server doesn't know yet. */
    private fun keepPendingAdds(server: List<ShoppingItemDto>, local: List<ShoppingItemDto>): List<ShoppingItemDto> {
        if (adds.isEmpty()) return server
        val pending = local.filter { l -> adds.any { it.id == l.id } && server.none { it.id == l.id } }
        return pending + server
    }

    private fun markReachable() {
        if (_uiState.value.serverUnreachable) _uiState.update { it.copy(serverUnreachable = false) }
    }

    private fun noteFailure(e: Throwable?) {
        if (e != null && isServerUnreachable(e) && !_uiState.value.serverUnreachable) {
            _uiState.update { it.copy(serverUnreachable = true) }
        }
    }

    private fun dequeueIfUnchanged(id: String, expected: PendingCheck) {
        val next = queue.dequeueIfUnchanged(id, expected)
        if (next !== queue) {
            queue = next
            persistAndReflect()
        }
    }

    private fun upsertItem(item: ShoppingItemDto) {
        _uiState.update { s ->
            val items = if (s.items.any { it.id == item.id }) {
                s.items.map { if (it.id == item.id) item else it }
            } else {
                listOf(item) + s.items
            }
            s.copy(items = items)
        }
    }

    private fun upsertList(list: ShoppingListDto) {
        _uiState.update { s ->
            val lists = if (s.lists.any { it.id == list.id }) {
                s.lists.map { if (it.id == list.id) list else it }
            } else {
                s.lists + list
            }
            s.copy(lists = lists)
        }
    }

    private fun observeWebSocket() {
        repository.connectWebSocket(token)
        // A (re)connected socket means the server is reachable (web WS `onOpen`): drain the offline
        // check-off queue AND refetch the list (#269). The flush only re-PUTs our own pending checks;
        // the refetch pulls in a partner's item/list changes made while our socket was dead, whose
        // WS frames we missed — without it those would stay stale until logout/login.
        repository.setWebSocketOnConnected {
            markReachable()
            flush()
            viewModelScope.launch { syncFromServer() }
        }
        viewModelScope.launch {
            repository.incomingEvents.collect { event ->
                when (event) {
                    // pending-aware: a check toggled on a still-queued add must not flicker back
                    is ShoppingWebSocketClient.WsEvent.ItemCreated -> upsertItemFromServer(event.item)
                    is ShoppingWebSocketClient.WsEvent.ItemUpdated -> upsertItemFromServer(event.item)
                    is ShoppingWebSocketClient.WsEvent.ItemDeleted -> {
                        _uiState.update { s -> s.copy(items = s.items.filter { it.id != event.item.id }) }
                        dequeue(event.item.id) // a queued check for a now-deleted item can never land
                        dequeueAdds(listOf(event.item.id))
                    }
                    is ShoppingWebSocketClient.WsEvent.ListCreated -> upsertList(event.list)
                    is ShoppingWebSocketClient.WsEvent.ListUpdated -> upsertList(event.list)
                    is ShoppingWebSocketClient.WsEvent.ListDeleted -> {
                        val goneList = event.list.id
                        // Our not-yet-sent adds were never part of that list on the server: keep them
                        // and re-file them instead of losing them with the list.
                        val queuedAddIds = adds.filter { it.listId == goneList }.map { it.id }.toSet()
                        val orphanIds = _uiState.value.items.filter { it.listId == goneList && it.id !in queuedAddIds }.map { it.id }
                        _uiState.update { s ->
                            s.copy(
                                lists = s.lists.filter { it.id != goneList },
                                items = s.items.filter { it.listId != goneList || it.id in queuedAddIds },
                            )
                        }
                        dequeueAll(orphanIds) // queued checks for items on a deleted list can't land
                        refileAdds(queuedAddIds)
                    }
                    // Any template create/update/delete → refetch the whole set (web parity, #215).
                    is ShoppingWebSocketClient.WsEvent.TemplateChanged -> loadTemplates()
                    // A category was added/renamed/reordered/deleted (#411) → refetch the catalog so
                    // the grouping headers + move-menu stay current.
                    is ShoppingWebSocketClient.WsEvent.CategoryChanged -> loadCategories()
                    // Rule changes don't affect the list view (rules only resolve at add-time,
                    // server-side), but keep the manage sheet's per-list rules fresh if it's open (#501).
                    is ShoppingWebSocketClient.WsEvent.CategoryRuleChanged -> if (_uiState.value.manageSheetOpen) loadManageRules()
                }
            }
        }
    }

    /**
     * Apply a server ITEM_UPDATED echo, but let a still-pending local check intent win over it for
     * the `checked`/`checkedAt` fields (the echo may carry an older state — e.g. our own in-flight
     * PUT after we re-toggled). Other fields (name/list) take the server value.
     */
    private fun upsertItemFromServer(server: ShoppingItemDto) {
        if (server.id !in queue) {
            upsertItem(server)
            return
        }
        _uiState.update { s ->
            val items = if (s.items.any { it.id == server.id }) {
                s.items.map { local ->
                    if (local.id == server.id) server.copy(checked = local.checked, checkedAt = local.checkedAt) else local
                }
            } else {
                listOf(server) + s.items
            }
            s.copy(items = items)
        }
    }

    private fun observeConnectivity(networkAvailable: Flow<Unit>) {
        viewModelScope.launch {
            networkAvailable.collect { flush() }
        }
    }

    /**
     * Periodic backstop: flaky store wifi often regains internet without ever firing a network or
     * socket callback, so poll while the queue is non-empty. The loop exits once the queue drains
     * (and is re-armed on the next [enqueue]), so it never spins when there is nothing to send.
     */
    private val hasPending: Boolean get() = !queue.isEmpty || adds.isNotEmpty()

    private fun ensureBackstop() {
        if (!hasPending) return
        if (backstopJob?.isActive == true) return
        backstopJob = viewModelScope.launch {
            while (hasPending) {
                delay(flushIntervalMs)
                if (hasPending) flush()
            }
        }
    }

    /**
     * Called from the UI when the app returns to the foreground (#269). Reconnects the channel if it
     * dropped, **re-syncs the list** and **flushes** the offline queue. A reconnect fires `onConnected`
     * (which does both), but if the socket survived the background no callback fires, so we also do it
     * here. Either way the list matches the server after a backgrounded change elsewhere and any
     * pending check-offs retry.
     */
    fun ensureConnected() {
        repository.ensureWebSocketConnected()
        flush()
        viewModelScope.launch { syncFromServer() }
    }

    override fun onCleared() {
        super.onCleared()
        repository.setWebSocketOnConnected(null)
        repository.disconnectWebSocket()
    }

    private companion object {
        const val FLUSH_INTERVAL_MS = 15_000L

        /** Neutral default list auto-created when a user adds an item before any list exists (#181).
         *  Deliberately generic — no user-specific naming (portable-over-hardcoded-household). */
        const val DEFAULT_LIST_NAME = "Einkaufsliste"
    }
}
