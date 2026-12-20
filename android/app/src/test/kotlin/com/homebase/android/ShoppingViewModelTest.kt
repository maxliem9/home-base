package com.homebase.android

import com.homebase.android.data.model.BatchAddShoppingResponse
import com.homebase.android.data.model.ShoppingCategoryDto
import com.homebase.android.data.model.ShoppingCategoryRuleDto
import com.homebase.android.data.model.ShoppingItemDto
import com.homebase.android.data.model.ShoppingLineInput
import com.homebase.android.data.model.ShoppingListDto
import com.homebase.android.data.model.ShoppingSuggestion
import com.homebase.android.data.model.ShoppingTemplateDto
import com.homebase.android.data.model.ShoppingTemplateItemDto
import com.homebase.android.data.model.UpdateShoppingItemRequest
import com.homebase.android.data.model.UpdateShoppingListRequest
import com.homebase.android.data.repository.ShoppingRepository
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.homebase.android.data.cache.SnapshotStore
import com.homebase.android.data.shopping.PendingAdd
import com.homebase.android.data.shopping.PendingCheck
import com.homebase.android.data.shopping.ShoppingPendingAddStore
import com.homebase.android.data.shopping.ShoppingClock
import com.homebase.android.data.shopping.ShoppingPendingStore
import com.homebase.android.data.shopping.ShoppingSnapshot
import com.homebase.android.data.websocket.ShoppingWebSocketClient
import com.homebase.android.ui.shopping.BUILTIN_CATEGORIES
import com.homebase.android.ui.shopping.ShoppingViewModel
import io.mockk.coEvery
import okhttp3.ResponseBody.Companion.toResponseBody
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: ShoppingRepository
    private val wsEvents = MutableSharedFlow<ShoppingWebSocketClient.WsEvent>()

    /** Captures the WS "(re)connected" callback the VM registers, so a test can fire it like a reconnect (#269). */
    private val onConnectedSlot = slot<() -> Unit>()
    private fun fireWsReconnect() = onConnectedSlot.captured.invoke()

    /** In-memory [ShoppingPendingStore] standing in for the SharedPreferences-backed one. */
    private class FakeStore(var data: MutableMap<String, PendingCheck> = mutableMapOf()) : ShoppingPendingStore {
        override suspend fun load(): Map<String, PendingCheck> = data.toMap()
        override suspend fun save(pending: Map<String, PendingCheck>) { data = pending.toMutableMap() }
    }

    /** In-memory [SnapshotStore] standing in for the SharedPreferences-backed read-cache (#517). */
    private class FakeSnapshotStore(var data: ShoppingSnapshot? = null) : SnapshotStore<ShoppingSnapshot> {
        override suspend fun load(): ShoppingSnapshot? = data
        override suspend fun save(snapshot: ShoppingSnapshot) { data = snapshot }
    }

    private lateinit var store: FakeStore
    // Monotonic clock so each toggle gets a distinct `at`.
    private var nowMs = 1_000L
    private val clock = ShoppingClock { nowMs }

    private fun item(
        id: String = "1",
        name: String = "Milch",
        checked: Boolean = false,
    ) = ShoppingItemDto(
        id = id, name = name, checked = checked,
        createdBy = "alice", createdAt = "2026-01-01T00:00:00Z",
    )

    private fun list(id: String = "L1", name: String = "Liste") = ShoppingListDto(
        id = id, name = name, createdBy = "alice", createdAt = "2026-01-01T00:00:00Z",
    )

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        repository = mockk(relaxed = true)
        store = FakeStore()
        addStore = FakeAddStore()
        idSeq = 0
        nowMs = 1_000L
        every { repository.incomingEvents } returns wsEvents
        // Capture the reconnect callback the VM registers (#269) so tests can fire it.
        every { repository.setWebSocketOnConnected(capture(onConnectedSlot)) } returns Unit
        // load() fetches both lists and items; default lists to empty unless a test overrides.
        coEvery { repository.getLists() } returns Result.success(emptyList())
        // init also loads templates (#215) — default to empty so existing tests are unaffected.
        coEvery { repository.getTemplates() } returns Result.success(emptyList())
        // init also preloads autocomplete suggestions (#400) — default to empty unless overridden.
        // any() covers the per-list scope arg (#412): the VM fetches getSuggestions(activeListId).
        coEvery { repository.getSuggestions(any()) } returns Result.success(emptyList())
        // init also fetches the editable category catalog (#411) — default to empty unless overridden;
        // an empty fetch leaves the state on its BUILTIN_CATEGORIES fallback (assert below). any()
        // covers the per-list scope arg (#412): the VM fetches getCategories(activeListId).
        coEvery { repository.getCategories(any()) } returns Result.success(emptyList())
    }

    // Owns each VM; clearing the store runs onCleared() → cancels viewModelScope (the backstop loop
    // and any parked in-flight flush). Cleared inside the test body (see [vmTest]) before runTest's
    // implicit final advanceUntilIdle, which would otherwise spin on those long-lived coroutines.
    private val vmStore = ViewModelStore()

    @After
    fun tearDown() {
        vmStore.clear()
        Dispatchers.resetMain()
    }

    /** runTest that always cancels the VM's coroutines before the implicit end-of-test drain. */
    private fun vmTest(body: suspend TestScope.() -> Unit) = kotlinx.coroutines.test.runTest {
        try {
            body()
        } finally {
            vmStore.clear()
        }
    }

    /** In-memory [ShoppingPendingAddStore] standing in for the SharedPreferences-backed offline add queue. */
    private class FakeAddStore(var data: List<PendingAdd> = emptyList()) : ShoppingPendingAddStore {
        override suspend fun load(): List<PendingAdd> = data
        override suspend fun save(pending: List<PendingAdd>) { data = pending }
    }

    private var addStore = FakeAddStore()

    // Deterministic client ids for offline adds: c1, c2, …
    private var idSeq = 0

    private fun createVm(
        networkAvailable: kotlinx.coroutines.flow.Flow<Unit> = emptyFlow(),
        snapshotStore: SnapshotStore<ShoppingSnapshot>? = null,
    ): ShoppingViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = ShoppingViewModel(
                repository = repository,
                token = "test-token",
                pendingStore = store,
                networkAvailable = networkAvailable,
                clock = clock,
                // Large interval so the backstop loop never fires inside advanceUntilIdle().
                flushIntervalMs = 10_000_000L,
                snapshotStore = snapshotStore,
                pendingAddStore = addStore,
                newItemId = { "c${++idSeq}" },
            ) as T
        }
        return ViewModelProvider(vmStore, factory)[ShoppingViewModel::class.java]
    }

    @Test
    fun `initial load populates items`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(listOf(item()))

        val vm = createVm()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(1, vm.uiState.value.items.size)
        assertEquals("Milch", vm.uiState.value.items[0].name)
    }

    @Test
    fun `setTileView toggles the view mode (#446)`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val vm = createVm()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.tileView) // tiles by default (web parity)
        vm.setTileView(false)
        assertFalse(vm.uiState.value.tileView)
        vm.setTileView(true)
        assertTrue(vm.uiState.value.tileView)
    }

    @Test
    fun `initial load failure sets error`() = vmTest {
        coEvery { repository.getItems() } returns Result.failure(RuntimeException("Network error"))

        val vm = createVm()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Network error", vm.uiState.value.error)
    }

    @Test
    fun `addItem prepends new item`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        val created = item(id = "2", name = "Brot")
        coEvery { repository.createItem("Brot", "L1", any(), any()) } returns Result.success(created)

        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("Brot")
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
        assertEquals("Brot", vm.uiState.value.items[0].name)
    }

    @Test
    fun `addItem files into the active list`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.createItem("Brot", "L1", any(), any()) } returns Result.success(item(id = "2", name = "Brot"))

        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("Brot")
        advanceUntilIdle()

        coVerify { repository.createItem("Brot", "L1", any(), any()) }
    }

    // --- Lists-first: no list-less items (#181) --------------------------------------------

    @Test
    fun `addItem with no lists auto-creates a default list and files the item into it`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())
        val defaultList = list(id = "new-list", name = "Einkaufsliste")
        coEvery { repository.createList("Einkaufsliste") } returns Result.success(defaultList)
        coEvery { repository.createItem("Brot", "new-list", any(), any()) } returns Result.success(
            item(id = "2", name = "Brot").copy(listId = "new-list"),
        )

        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("Brot")
        advanceUntilIdle()

        // A default list was created and the item is filed under it — never list-less.
        coVerify { repository.createList("Einkaufsliste") }
        coVerify { repository.createItem("Brot", "new-list", any(), any()) }
        coVerify(exactly = 0) { repository.createItem(any(), null, any(), any()) }
        assertEquals("new-list", vm.uiState.value.activeListId)
        assertEquals(1, vm.uiState.value.lists.size)
        assertEquals("new-list", vm.uiState.value.items.single().listId)
    }

    @Test
    fun `addItem with no lists keeps the item queued when list creation fails`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())
        coEvery { repository.createList("Einkaufsliste") } returns Result.failure(RuntimeException("boom"))

        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("Brot")
        runCurrent()

        // List creation failed → no list-less POST; the item is kept, pending, and retried later.
        coVerify(exactly = 0) { repository.createItem(any(), any(), any(), any()) }
        val shown = vm.uiState.value.items.single()
        assertEquals("Brot", shown.name)
        assertTrue(vm.uiState.value.isPending(shown.id))
        assertEquals("boom", vm.uiState.value.error)
    }

    @Test
    fun `two concurrent adds on a fresh state create exactly one default list and share it`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())

        // Gated createList: every invocation parks on `gate`, and each would mint a DISTINCT list id.
        // Without serialization both adds pass the "no list yet" check and call createList → two
        // lists. The ensureListMutex must collapse this to a single create that both adds reuse.
        val gate = CompletableDeferred<Unit>()
        var createListCalls = 0
        coEvery { repository.createList("Einkaufsliste") } coAnswers {
            val n = ++createListCalls
            gate.await()
            Result.success(list(id = "new-list-$n", name = "Einkaufsliste"))
        }
        coEvery { repository.createItem(any(), any(), any(), any()) } coAnswers {
            val name = firstArg<String>()
            val listId = secondArg<String>()
            Result.success(item(id = "item-$name", name = name).copy(listId = listId))
        }

        val vm = createVm()
        advanceUntilIdle()

        // Two quick submits before either create completes (Enter-Enter; the field isn't disabled).
        vm.addItem("A")
        vm.addItem("B")
        runCurrent() // both coroutines start; the first parks in createList, the second on the mutex

        gate.complete(Unit) // release the (single) in-flight create
        advanceUntilIdle()

        // Exactly one default list ever created; the second add reused it.
        coVerify(exactly = 1) { repository.createList("Einkaufsliste") }
        assertEquals(1, createListCalls)
        assertEquals(1, vm.uiState.value.lists.size)
        // Both items landed on the same single list — nothing split across a duplicate tab.
        assertEquals(2, vm.uiState.value.items.size)
        val listIds = vm.uiState.value.items.map { it.listId }.toSet()
        assertEquals(setOf("new-list-1"), listIds)
        coVerify(exactly = 0) { repository.createItem(any(), null, any(), any()) }
    }

    // --- Named createList double-submit guard (#191) ---------------------------------------

    @Test
    fun `two concurrent createList calls create exactly one list (single-flight double-tap guard)`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())

        // Gated createList: the first call parks on `gate`; a second concurrent call (the double-tap)
        // must be ignored by the single-flight guard rather than firing a second create → two lists.
        // Distinct ids per call so a second create would be observable as a second list.
        val gate = CompletableDeferred<Unit>()
        var createListCalls = 0
        coEvery { repository.createList("Drogerie") } coAnswers {
            val n = ++createListCalls
            gate.await()
            Result.success(list(id = "list-$n", name = "Drogerie"))
        }

        val vm = createVm()
        advanceUntilIdle()

        // Double-tap "Erstellen" before the first create completes (the sheet isn't dismissed yet).
        vm.createList("Drogerie")
        vm.createList("Drogerie")
        runCurrent() // the first call parks in createList; the second is dropped by the guard

        gate.complete(Unit) // release the single in-flight create
        advanceUntilIdle()

        // Exactly one create reached the repository; only one list exists.
        coVerify(exactly = 1) { repository.createList("Drogerie") }
        assertEquals(1, createListCalls)
        assertEquals(1, vm.uiState.value.lists.size)
        assertEquals("list-1", vm.uiState.value.activeListId)
    }

    @Test
    fun `a sequential second createList still creates a second list (deliberate second list)`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())
        // Two separate, deliberate creates of a same-named list: both must land (the guard collapses
        // only a concurrent burst, never a later separate user action). Distinct ids per call.
        var createListCalls = 0
        coEvery { repository.createList("Drogerie") } coAnswers {
            Result.success(list(id = "list-${++createListCalls}", name = "Drogerie"))
        }

        val vm = createVm()
        advanceUntilIdle()

        vm.createList("Drogerie")
        advanceUntilIdle() // first create fully resolves → guard clears
        vm.createList("Drogerie")
        advanceUntilIdle()

        // Both deliberate creates went through → two lists, even with the same name.
        coVerify(exactly = 2) { repository.createList("Drogerie") }
        assertEquals(2, createListCalls)
        assertEquals(2, vm.uiState.value.lists.size)
        assertEquals("list-2", vm.uiState.value.activeListId)
    }

    @Test
    fun `createList with blank name does nothing`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        vm.createList("   ")
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.createList(any()) }
        assertTrue(vm.uiState.value.lists.isEmpty())
    }

    @Test
    fun `addIngredients with no list auto-creates the default list instead of a list-less batch`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())
        val defaultList = list(id = "new-list", name = "Einkaufsliste")
        coEvery { repository.createList("Einkaufsliste") } returns Result.success(defaultList)
        coEvery { repository.batchAdd("new-list", any()) } returns Result.success(
            BatchAddShoppingResponse(
                added = 1, merged = 0, skipped = 0,
                items = listOf(item(id = "10", name = "200 g Mehl").copy(listId = "new-list")),
            ),
        )

        val vm = createVm()
        advanceUntilIdle()

        var addedSeen = -1
        // No explicit listId and no active list → must route through ensureDefaultList, never null.
        vm.addIngredients(null, listOf(ShoppingLineInput("Mehl", 200.0, "g"))) { a, _ -> addedSeen = a }
        advanceUntilIdle()

        coVerify { repository.createList("Einkaufsliste") }
        coVerify { repository.batchAdd("new-list", any()) }
        coVerify(exactly = 0) { repository.batchAdd(null, any()) }
        assertEquals(1, addedSeen)
        assertEquals("new-list", vm.uiState.value.items.single().listId)
    }

    @Test
    fun `addIngredients with no list skips the batch when list creation fails`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(emptyList())
        coEvery { repository.createList("Einkaufsliste") } returns Result.failure(RuntimeException("boom"))

        val vm = createVm()
        advanceUntilIdle()

        var addedSeen = -1
        var mergedSeen = -1
        vm.addIngredients(null, listOf(ShoppingLineInput("Mehl", 200.0, "g"))) { a, m ->
            addedSeen = a; mergedSeen = m
        }
        advanceUntilIdle()

        // List creation failed → no batch-add with a null list; the callback reports nothing added.
        coVerify(exactly = 0) { repository.batchAdd(any(), any()) }
        assertEquals(0, addedSeen)
        assertEquals(0, mergedSeen)
        assertEquals("boom", vm.uiState.value.error)
        assertTrue(vm.uiState.value.items.isEmpty())
    }

    @Test
    fun `pre-existing list-less items are migrated into the first list on load`() = vmTest {
        val orphan = item(id = "o1", name = "Altlast").copy(listId = null)
        coEvery { repository.getItems() } returns Result.success(listOf(orphan))
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.updateItem("o1", UpdateShoppingItemRequest(listId = "L1")) } returns
            Result.success(orphan.copy(listId = "L1"))

        val vm = createVm()
        advanceUntilIdle()

        coVerify { repository.updateItem("o1", UpdateShoppingItemRequest(listId = "L1")) }
        assertEquals("L1", vm.uiState.value.items.single().listId)
    }

    @Test
    fun `a failed migration leaves the orphan list-less but still visible on the first list`() = vmTest {
        val orphan = item(id = "o1", name = "Altlast").copy(listId = null)
        coEvery { repository.getItems() } returns Result.success(listOf(orphan))
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.updateItem("o1", UpdateShoppingItemRequest(listId = "L1")) } returns
            Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        // Best-effort: the PUT failed, the row stays list-less, no blocking error surfaced…
        assertNull(vm.uiState.value.error)
        assertNull(vm.uiState.value.items.single().listId)
        // …but the safety net keeps it reachable on the first (active) list.
        assertEquals(1, vm.uiState.value.visibleItems.size)
        assertEquals("o1", vm.uiState.value.visibleItems.single().id)
    }

    @Test
    fun `no migration PUT when there are no list-less items`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1").copy(listId = "L1")))
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))

        val vm = createVm()
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.updateItem(any(), match { it.listId != null }) }
    }

    @Test
    fun `addItem with blank name does nothing`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("   ")
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.createItem(any(), any(), any(), any()) }
        assertTrue(vm.uiState.value.items.isEmpty())
    }

    @Test
    fun `toggleChecked replaces item with updated copy`() = vmTest {
        val original = item(id = "1", checked = false)
        val updated = original.copy(checked = true, checkedAt = "2026-01-02T00:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) } returns Result.success(updated)

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.items[0].checked)
    }

    @Test
    fun `deleteItem removes it from list`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1")))
        coEvery { repository.deleteItem("1") } returns Result.success(Unit)

        val vm = createVm()
        advanceUntilIdle()

        vm.deleteItem("1")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.items.isEmpty())
    }

    // --- Suggestions + category move (#400) ------------------------------------------------

    @Test
    fun `init loads suggestions into state`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getSuggestions() } returns Result.success(
            listOf(
                ShoppingSuggestion(name = "Milch", category = "DAIRY", icon = "🥛", count = 7),
                ShoppingSuggestion(name = "Brot", category = "BAKERY", icon = "🍞", count = 3),
            ),
        )

        val vm = createVm()
        advanceUntilIdle()

        assertEquals(listOf("Milch", "Brot"), vm.uiState.value.suggestions.map { it.name })
        assertEquals("DAIRY", vm.uiState.value.suggestions[0].category)
        assertEquals(7, vm.uiState.value.suggestions[0].count)
    }

    @Test
    fun `a failed suggestions load leaves the list empty and does not error`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getSuggestions() } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.suggestions.isEmpty())
        // Suggestions are non-fatal background data — must not clobber the item error.
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `moveItemCategory optimistically recategorizes the item and PUTs the category`() = vmTest {
        val original = item(id = "1", name = "Apfelsaft").copy(category = "OTHER")
        val updated = original.copy(category = "DRINKS", icon = "🥤")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        val req = slot<UpdateShoppingItemRequest>()
        coEvery { repository.updateItem(eq("1"), capture(req)) } returns Result.success(updated)

        val vm = createVm()
        advanceUntilIdle()

        vm.moveItemCategory(original, "DRINKS")
        runCurrent() // synchronous optimistic update first, before the PUT resolves

        // Optimistic: the item already shows the new category on the same frame.
        assertEquals("DRINKS", vm.uiState.value.items.single { it.id == "1" }.category)

        advanceUntilIdle() // PUT lands → server row (with icon) merged in

        // Exactly a {category} PUT was sent — no checked/listId/name fields ride along.
        coVerify { repository.updateItem("1", UpdateShoppingItemRequest(category = "DRINKS")) }
        assertEquals("DRINKS", req.captured.category)
        assertNull(req.captured.checked)
        assertNull(req.captured.listId)
        assertNull(req.captured.name)
        // The server echo replaced the row, bringing the resolved icon along.
        assertEquals("🥤", vm.uiState.value.items.single { it.id == "1" }.icon)
    }

    @Test
    fun `moveItemCategory to the same category is a no-op`() = vmTest {
        val original = item(id = "1").copy(category = "DAIRY")
        coEvery { repository.getItems() } returns Result.success(listOf(original))

        val vm = createVm()
        advanceUntilIdle()

        vm.moveItemCategory(original, "DAIRY")
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.updateItem(any(), any()) }
    }

    @Test
    fun `moveItemCategory resyncs from the server on failure`() = vmTest {
        val original = item(id = "1", name = "Apfelsaft").copy(category = "OTHER")
        // First getItems() is the initial load; the resync after the failed PUT returns the
        // server's authoritative (still OTHER) row, reverting the optimistic change.
        coEvery { repository.getItems() } returnsMany listOf(
            Result.success(listOf(original)),
            Result.success(listOf(original)),
        )
        coEvery { repository.getLists() } returns Result.success(emptyList())
        coEvery { repository.updateItem(eq("1"), any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        vm.moveItemCategory(original, "DRINKS")
        advanceUntilIdle()

        // The PUT failed → the error surfaces and the resync restores the server category.
        assertEquals("offline", vm.uiState.value.error)
        assertEquals("OTHER", vm.uiState.value.items.single { it.id == "1" }.category)
    }

    // --- Editable category catalog (#411) --------------------------------------------------

    private fun category(
        key: String,
        label: String = key,
        emoji: String = "🍎",
        sortOrder: Int = 0,
        isBuiltin: Boolean = false,
    ) = ShoppingCategoryDto(key = key, label = label, emoji = emoji, sortOrder = sortOrder, isBuiltin = isBuiltin)

    @Test
    fun `init fetches the category catalog into state`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getCategories() } returns Result.success(
            listOf(
                category("PRODUCE", "Obst & Gemüse", "🥦", 0, isBuiltin = true),
                category("GRILL", "Grillen", "🔥", 1),
            ),
        )

        val vm = createVm()
        advanceUntilIdle()

        assertEquals(listOf("PRODUCE", "GRILL"), vm.uiState.value.categories.map { it.key })
        assertEquals("Grillen", vm.uiState.value.categories[1].label)
        assertEquals("🔥", vm.uiState.value.categories[1].emoji)
    }

    @Test
    fun `a failed category fetch leaves the builtins fallback and does not error`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getCategories() } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        // The catalog is non-fatal background data: state keeps its BUILTIN_CATEGORIES seed…
        assertEquals(BUILTIN_CATEGORIES, vm.uiState.value.categories)
        // …and the failure must not clobber the item error channel.
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a category WS event refetches the catalog`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        // First load returns one category; after the WS event the refetch returns two.
        coEvery { repository.getCategories() } returnsMany listOf(
            Result.success(listOf(category("PRODUCE", "Obst & Gemüse", "🥦", 0, isBuiltin = true))),
            Result.success(
                listOf(
                    category("PRODUCE", "Obst & Gemüse", "🥦", 0, isBuiltin = true),
                    category("GRILL", "Grillen", "🔥", 1),
                ),
            ),
        )

        val vm = createVm()
        advanceUntilIdle()
        assertEquals(listOf("PRODUCE"), vm.uiState.value.categories.map { it.key })

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.CategoryChanged)
        advanceUntilIdle()

        assertEquals(listOf("PRODUCE", "GRILL"), vm.uiState.value.categories.map { it.key })
        coVerify(atLeast = 2) { repository.getCategories() }
    }

    @Test
    fun `a rule WS event does not refetch the catalog (no-op in the shopping view)`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getCategories() } returns Result.success(
            listOf(category("PRODUCE", "Obst & Gemüse", "🥦", 0, isBuiltin = true)),
        )

        val vm = createVm()
        advanceUntilIdle()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.CategoryRuleChanged)
        advanceUntilIdle()

        // Rules only resolve at add-time server-side; the shopping view ignores the event, so the
        // catalog is fetched exactly once (the initial load).
        coVerify(exactly = 1) { repository.getCategories() }
    }

    @Test
    fun `clearError removes error from state`() = vmTest {
        coEvery { repository.getItems() } returns Result.failure(RuntimeException("oops"))

        val vm = createVm()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.error)
        vm.clearError()
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `addIngredients upserts returned items and reports counts`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val created = item(id = "10", name = "200 g Mehl")
        coEvery { repository.batchAdd(any(), any()) } returns Result.success(
            BatchAddShoppingResponse(added = 1, merged = 0, skipped = 0, items = listOf(created)),
        )

        val vm = createVm()
        advanceUntilIdle()

        var addedSeen = -1
        var mergedSeen = -1
        vm.addIngredients("list-1", listOf(ShoppingLineInput("Mehl", 200.0, "g"))) { a, m ->
            addedSeen = a; mergedSeen = m
        }
        advanceUntilIdle()

        assertEquals(1, addedSeen)
        assertEquals(0, mergedSeen)
        assertEquals(1, vm.uiState.value.items.size)
        assertEquals("200 g Mehl", vm.uiState.value.items[0].name)
    }

    @Test
    fun `addIngredients with empty lines skips the request`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        var reported = false
        vm.addIngredients("list-1", emptyList()) { _, _ -> reported = true }
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.batchAdd(any(), any()) }
        assertTrue(reported)
    }

    @Test
    fun `WS ItemCreated adds item without duplicate`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        val incoming = item(id = "ws-1", name = "Eier")
        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemCreated(incoming))
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
        assertEquals("ws-1", vm.uiState.value.items[0].id)
    }

    @Test
    fun `WS ItemCreated does not add duplicate`() = vmTest {
        val existing = item(id = "1")
        coEvery { repository.getItems() } returns Result.success(listOf(existing))

        val vm = createVm()
        advanceUntilIdle()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemCreated(existing))
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
    }

    @Test
    fun `WS ItemUpdated updates item in place`() = vmTest {
        val original = item(id = "1", name = "Alt")
        coEvery { repository.getItems() } returns Result.success(listOf(original))

        val vm = createVm()
        advanceUntilIdle()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemUpdated(original.copy(name = "Neu")))
        advanceUntilIdle()

        assertEquals("Neu", vm.uiState.value.items[0].name)
    }

    @Test
    fun `WS ItemDeleted removes item`() = vmTest {
        val existing = item(id = "1")
        coEvery { repository.getItems() } returns Result.success(listOf(existing))

        val vm = createVm()
        advanceUntilIdle()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemDeleted(existing))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.items.isEmpty())
    }

    // --- Offline-resilient check-off (issue #170) ------------------------------------------

    @Test
    fun `toggleChecked updates optimistically before the network responds`() = vmTest {
        val original = item(id = "1", checked = false)
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        // updateItem never completes within this test → the optimistic state must already show.
        coEvery { repository.updateItem(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        runCurrent() // run the synchronous optimistic update; the PUT stays in flight

        assertTrue("checked flips immediately", vm.uiState.value.items[0].checked)
        assertNotNull("checkedAt set locally for cart ordering", vm.uiState.value.items[0].checkedAt)
        assertTrue("item shows the not-synced marker", vm.uiState.value.isPending("1"))
    }

    @Test
    fun `pending check is persisted to the durable store`() = vmTest {
        val original = item(id = "1", checked = false)
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.updateItem(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        runCurrent()

        assertEquals(true, store.data["1"]?.checked)
    }

    @Test
    fun `successful flush clears the pending marker and persisted entry`() = vmTest {
        val original = item(id = "1", checked = false)
        val updated = original.copy(checked = true, checkedAt = "2026-01-02T00:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) } returns Result.success(updated)

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        advanceUntilIdle() // flush runs and lands

        assertFalse(vm.uiState.value.isPending("1"))
        assertTrue(store.data.isEmpty())
        assertTrue(vm.uiState.value.items[0].checked)
    }

    @Test
    fun `offline check stays optimistic, pending and queued`() = vmTest {
        val original = item(id = "1", checked = false)
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.updateItem("1", any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        runCurrent() // optimistic update + one failed flush attempt; do NOT advance the backstop timer

        assertTrue("stays optimistically checked", vm.uiState.value.items[0].checked)
        assertTrue("still marked not-synced", vm.uiState.value.isPending("1"))
        assertEquals("intent survives in the durable store", true, store.data["1"]?.checked)
        assertNull("offline failure is not surfaced as a blocking error", vm.uiState.value.error)
    }

    @Test
    fun `queue restored from the store on init shows as pending`() = vmTest {
        store.data = mutableMapOf("1" to PendingCheck(checked = true, at = 500L))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1", checked = true)))
        // keep the restored entry unsent so it stays visible
        coEvery { repository.updateItem(any(), any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        runCurrent()

        assertTrue("restored entry is marked pending from the first frame", vm.uiState.value.isPending("1"))
    }

    @Test
    fun `WS ItemDeleted discards a pending check for that item`() = vmTest {
        val original = item(id = "1", checked = false)
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.updateItem("1", any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)
        runCurrent()
        assertTrue(vm.uiState.value.isPending("1"))

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemDeleted(original))
        runCurrent()

        assertFalse("pending entry dropped on delete", vm.uiState.value.isPending("1"))
        assertTrue("durable store no longer holds it", store.data.isEmpty())
    }

    @Test
    fun `unchecking clears the local checkedAt`() = vmTest {
        val checkedItem = item(id = "1", checked = true).copy(checkedAt = "2026-01-01T10:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(checkedItem))
        coEvery { repository.updateItem("1", any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(checkedItem)
        runCurrent()

        assertFalse(vm.uiState.value.items[0].checked)
        assertNull(vm.uiState.value.items[0].checkedAt)
    }

    @Test
    fun `re-toggle while in flight keeps the newer intent`() = vmTest {
        val original = item(id = "1", checked = false)
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        // First flush attempt (checked=true) fails offline; the user re-toggles to false meanwhile.
        coEvery { repository.updateItem("1", any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        advanceUntilIdle()

        vm.toggleChecked(original)               // → true, at=1000
        runCurrent()
        nowMs = 2_000L
        vm.toggleChecked(original.copy(checked = true)) // → false, at=2000
        runCurrent()

        assertFalse("optimistic state reflects the newer toggle", vm.uiState.value.items[0].checked)
        assertEquals("queue holds the newer intent", false, store.data["1"]?.checked)
        assertEquals(2_000L, store.data["1"]?.at)
    }

    @Test
    fun `a retry that succeeds on a later trigger clears the pending entry and marker`() = vmTest {
        val original = item(id = "1", checked = false)
        val updated = original.copy(checked = true, checkedAt = "2026-01-02T00:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        // First flush fails offline; a later trigger (networkAvailable) retries and lands.
        var online = false
        coEvery { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) } coAnswers {
            if (online) Result.success(updated) else Result.failure(java.io.IOException("offline"))
        }
        val network = MutableSharedFlow<Unit>()

        val vm = createVm(networkAvailable = network)
        advanceUntilIdle()

        vm.toggleChecked(original)
        // runCurrent (not advanceUntilIdle): the queue stays non-empty while offline, so advancing
        // virtual time would fire the (armed) backstop loop forever. We only need the immediate
        // optimistic update + the first failed flush attempt here.
        runCurrent()
        assertTrue("still pending after the offline attempt", vm.uiState.value.isPending("1"))
        assertEquals("intent still queued", true, store.data["1"]?.checked)

        // Connectivity returns → the network-available trigger flushes again, now succeeding. The
        // queue drains here, so advanceUntilIdle is safe (the backstop loop exits once empty).
        online = true
        network.emit(Unit)
        advanceUntilIdle()

        assertFalse("pending marker gone after the retry lands", vm.uiState.value.isPending("1"))
        assertTrue("durable store cleared after the retry lands", store.data.isEmpty())
        assertTrue("item reflects the server's checked state", vm.uiState.value.items[0].checked)
    }

    @Test
    fun `a pending entry restored on init is re-PUT and cleared`() = vmTest {
        // Previous session left a queued check on disk; this session must actually re-send it.
        store.data = mutableMapOf("1" to PendingCheck(checked = true, at = 500L))
        val restoredItem = item(id = "1", checked = true).copy(checkedAt = "2026-01-01T09:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(restoredItem))
        coEvery { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) } returns
            Result.success(restoredItem)

        val vm = createVm()
        advanceUntilIdle() // restore → flush re-PUTs the entry → lands

        coVerify(exactly = 1) { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) }
        assertFalse("restored entry no longer pending once re-sent", vm.uiState.value.isPending("1"))
        assertTrue("durable store cleared after the restored entry lands", store.data.isEmpty())
    }

    @Test
    fun `a delete during an in-flight flush PUT does not resurrect the item`() = vmTest {
        val original = item(id = "1", checked = false)
        val staleEcho = original.copy(checked = true, checkedAt = "2026-01-02T00:00:00Z")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        coEvery { repository.deleteItem("1") } returns Result.success(Unit)
        // The flush PUT parks on this gate; the test deletes the item, then releases it. The PUT then
        // "succeeds" with a now-stale echo that must NOT re-add the deleted row.
        val putGate = CompletableDeferred<Unit>()
        coEvery { repository.updateItem("1", UpdateShoppingItemRequest(checked = true)) } coAnswers {
            putGate.await()
            Result.success(staleEcho)
        }

        val vm = createVm()
        advanceUntilIdle()

        // runCurrent throughout: while the PUT is parked the queue stays non-empty, so advancing
        // virtual time would spin the armed backstop loop. runCurrent processes the immediately
        // ready continuations without firing the (far-future) backstop delay.
        vm.toggleChecked(original) // enqueue + flush; the PUT now parks on putGate
        runCurrent()
        assertTrue("the check-off is in flight", vm.uiState.value.isPending("1"))

        vm.deleteItem("1") // delete arrives while the PUT is suspended: removes row + dequeues
        runCurrent()
        assertTrue("item gone after delete", vm.uiState.value.items.none { it.id == "1" })

        putGate.complete(Unit) // the parked PUT resumes and returns its stale success
        runCurrent()

        assertTrue("stale PUT success must not resurrect the deleted item", vm.uiState.value.items.none { it.id == "1" })
        assertFalse("no lingering pending marker", vm.uiState.value.isPending("1"))
        assertTrue("durable store is empty", store.data.isEmpty())
    }

    // --- Templates (named standard lists, #215) ------------------------------------------------

    private fun template(
        id: String = "t1",
        name: String = "Wocheneinkauf",
        items: List<String> = listOf("Milch", "Brot", "Eier"),
    ) = ShoppingTemplateDto(
        id = id, name = name,
        items = items.mapIndexed { i, n -> ShoppingTemplateItemDto(id = "$id-$i", name = n, sortOrder = i) },
        createdBy = "alice", createdAt = "2026-01-01T00:00:00Z",
    )

    @Test
    fun `init loads templates into state`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getTemplates() } returns Result.success(listOf(template()))

        val vm = createVm()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.templates.size)
        assertEquals(listOf("Milch", "Brot", "Eier"), vm.uiState.value.templates[0].items.map { it.name })
    }

    @Test
    fun `applyTemplate batch-adds the selected names to the active list`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        val lines = slot<List<ShoppingLineInput>>()
        coEvery { repository.batchAdd(eq("L1"), capture(lines)) } returns Result.success(
            BatchAddShoppingResponse(added = 2, merged = 0, skipped = 0, items = emptyList()),
        )

        val vm = createVm()
        advanceUntilIdle()

        var addedSeen = -1
        // User unticked "Brot": only the two chosen names are applied.
        vm.applyTemplate(listOf("Milch", "Eier")) { a, _ -> addedSeen = a }
        advanceUntilIdle()

        assertEquals(2, addedSeen)
        coVerify { repository.batchAdd("L1", any()) }
        // Names only, no amount/unit (templates carry just names).
        assertEquals(listOf("Milch", "Eier"), lines.captured.map { it.name })
        assertTrue(lines.captured.all { it.amount == null && it.unit == null })
    }

    @Test
    fun `createTemplate upserts the returned template`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createTemplate("Drogerie", listOf("Zahnpasta")) } returns
            Result.success(template(id = "t9", name = "Drogerie", items = listOf("Zahnpasta")))

        val vm = createVm()
        advanceUntilIdle()

        var done = false
        vm.createTemplate("Drogerie", listOf("Zahnpasta")) { done = true }
        advanceUntilIdle()

        assertTrue(done)
        coVerify { repository.createTemplate("Drogerie", listOf("Zahnpasta")) }
        assertEquals(1, vm.uiState.value.templates.size)
        assertEquals("Drogerie", vm.uiState.value.templates[0].name)
    }

    @Test
    fun `createTemplate with a blank name no-ops`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        vm.createTemplate("   ", listOf("X"))
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.createTemplate(any(), any()) }
    }

    @Test
    fun `updateTemplate replaces the template in state`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getTemplates() } returns Result.success(listOf(template(id = "t1", name = "Alt")))
        coEvery { repository.updateTemplate("t1", "Neu", listOf("Salz")) } returns
            Result.success(template(id = "t1", name = "Neu", items = listOf("Salz")))

        val vm = createVm()
        advanceUntilIdle()

        vm.updateTemplate("t1", "Neu", listOf("Salz"))
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.templates.size)
        assertEquals("Neu", vm.uiState.value.templates.first { it.id == "t1" }.name)
        assertEquals(listOf("Salz"), vm.uiState.value.templates.first { it.id == "t1" }.items.map { it.name })
    }

    @Test
    fun `deleteTemplate removes it from state`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getTemplates() } returns Result.success(listOf(template(id = "t1"), template(id = "t2")))
        coEvery { repository.deleteTemplate("t1") } returns Result.success(Unit)

        val vm = createVm()
        advanceUntilIdle()
        assertEquals(2, vm.uiState.value.templates.size)

        vm.deleteTemplate("t1")
        advanceUntilIdle()

        assertEquals(listOf("t2"), vm.uiState.value.templates.map { it.id })
    }

    @Test
    fun `a template WS event refetches the template list`() = vmTest {
        coEvery { repository.getItems() } returns Result.success(emptyList())
        // First load empty; after the WS event the refetch returns one template.
        coEvery { repository.getTemplates() } returnsMany listOf(
            Result.success(emptyList()),
            Result.success(listOf(template(id = "t1"))),
        )

        val vm = createVm()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.templates.isEmpty())

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.TemplateChanged(template(id = "t1")))
        advanceUntilIdle()

        assertEquals(listOf("t1"), vm.uiState.value.templates.map { it.id })
        coVerify(atLeast = 2) { repository.getTemplates() }
    }

    // --- #269: reconnect re-syncs the LIST (not just the offline queue) + pull-to-refresh ---

    @Test
    fun `WS reconnect refetches the item list so a partner's change appears`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        // Items carry their list so the list-less migration sweep finds nothing to adopt.
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1", name = "Milch").copy(listId = "L1")))

        val vm = createVm()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.items.size)

        // While our socket was dead the partner added an item; on reconnect we refetch the list.
        coEvery { repository.getItems() } returns Result.success(
            listOf(
                item(id = "1", name = "Milch").copy(listId = "L1"),
                item(id = "2", name = "Brot").copy(listId = "L1"),
            ),
        )
        fireWsReconnect()
        advanceUntilIdle()

        assertEquals(setOf("1", "2"), vm.uiState.value.items.map { it.id }.toSet())
    }

    @Test
    fun `WS reconnect re-sync does not clobber a still-pending offline check`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        val original = item(id = "1", name = "Milch", checked = false).copy(listId = "L1")
        coEvery { repository.getItems() } returns Result.success(listOf(original))
        // The check-off PUT never lands (offline) so the intent stays queued.
        coEvery { repository.updateItem(eq("1"), any()) } returns Result.failure(java.io.IOException("offline"))

        val vm = createVm()
        runCurrent() // initial load + queue restore; do NOT advance the backstop timer

        vm.toggleChecked(original) // optimistic check + enqueue; PUT fails, stays pending
        runCurrent()
        assertTrue(vm.uiState.value.isPending("1"))
        assertTrue(vm.uiState.value.items.first { it.id == "1" }.checked)

        // Reconnect re-sync: the server still reports it unchecked (our PUT never landed). The merge
        // must let the pending local check win, not revert the checkbox under the user.
        coEvery { repository.getItems() } returns Result.success(listOf(original.copy(checked = false)))
        fireWsReconnect()
        runCurrent()

        assertTrue(vm.uiState.value.items.first { it.id == "1" }.checked)
        assertTrue(vm.uiState.value.isPending("1"))
    }

    @Test
    fun `WS reconnect re-sync keeps existing items on a transient failure`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1", name = "Milch").copy(listId = "L1")))

        val vm = createVm()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.items.size)

        coEvery { repository.getItems() } returns Result.failure(RuntimeException("down"))
        fireWsReconnect()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `refresh refetches lists and items`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())

        val vm = createVm()
        advanceUntilIdle()

        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "r", name = "Neu").copy(listId = "L1")))
        vm.refresh()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.items.size)
        assertFalse(vm.uiState.value.isLoading)
    }

    // ---- Per-list category sets (#412) ----

    @Test
    fun `toggleOwnCategories flips the active list and refetches scoped categories`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt")
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.updateList("L9", UpdateShoppingListRequest(ownCategories = true)) } returns
            Result.success(baumarkt.copy(ownCategories = true))
        val vm = createVm()
        advanceUntilIdle()

        vm.toggleOwnCategories(true)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.activeList?.ownCategories == true)
        coVerify { repository.updateList("L9", UpdateShoppingListRequest(ownCategories = true)) }
        // categories were (re)fetched scoped to the list, not the shared catalog
        coVerify { repository.getCategories("L9") }
    }

    @Test
    fun `loadManageCategories exposes only the list's own categories (excludes shared OTHER)`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val werkzeug = ShoppingCategoryDto("WERKZEUG", "Werkzeug", "🔧", 0, false, listId = "L9")
        val other = ShoppingCategoryDto("OTHER", "Sonstiges", "❓", 9, true, listId = null)
        coEvery { repository.getCategories("L9") } returns Result.success(listOf(werkzeug, other))
        val vm = createVm()
        advanceUntilIdle()

        vm.loadManageCategories()
        advanceUntilIdle()

        assertEquals(listOf("WERKZEUG"), vm.uiState.value.manageCategories.map { it.key })
    }

    @Test
    fun `saveManageCategory creates a category scoped to the active list`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createCategory(label = "Werkzeug", emoji = "🔧", listId = "L9") } returns
            Result.success(ShoppingCategoryDto("WERKZEUG", "Werkzeug", "🔧", 0, false, listId = "L9"))
        val vm = createVm()
        advanceUntilIdle()

        vm.saveManageCategory(key = null, label = "Werkzeug", emoji = "🔧")
        advanceUntilIdle()

        coVerify { repository.createCategory(label = "Werkzeug", emoji = "🔧", listId = "L9") }
    }

    // --- Per-list auto-resolve rules (#501) ----------------------------------------------------

    @Test
    fun `loadManageRules fetches the active list's own rules`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val rule = ShoppingCategoryRuleDto("bohrer", "Bohrer", "WERKZEUG", "🛠️", listId = "L9")
        coEvery { repository.getCategoryRules("L9") } returns Result.success(listOf(rule))
        val vm = createVm()
        advanceUntilIdle()

        vm.loadManageRules()
        advanceUntilIdle()

        assertEquals(listOf("Bohrer"), vm.uiState.value.manageRules.map { it.displayName })
        coVerify { repository.getCategoryRules("L9") }
    }

    @Test
    fun `saveManageRule upserts a rule scoped to the active list`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.upsertCategoryRule(displayName = "Bohrer", category = "WERKZEUG", icon = "🛠️", listId = "L9") } returns
            Result.success(ShoppingCategoryRuleDto("bohrer", "Bohrer", "WERKZEUG", "🛠️", listId = "L9"))
        coEvery { repository.getCategoryRules("L9") } returns Result.success(emptyList())
        val vm = createVm()
        advanceUntilIdle()

        vm.saveManageRule(originalName = null, displayName = "Bohrer", category = "WERKZEUG", icon = "🛠️")
        advanceUntilIdle()

        coVerify { repository.upsertCategoryRule(displayName = "Bohrer", category = "WERKZEUG", icon = "🛠️", listId = "L9") }
    }

    // --- Manage-sheet live refresh + state cleanup (#538) --------------------------------------

    @Test
    fun `a rule WS event refreshes the manage sheet even when it started empty`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        // Sheet opens on an empty dictionary; the partner then adds the FIRST rule.
        val rule = ShoppingCategoryRuleDto("bohrer", "Bohrer", "WERKZEUG", "🛠️", listId = "L9")
        coEvery { repository.getCategoryRules("L9") } returnsMany listOf(
            Result.success(emptyList()),
            Result.success(listOf(rule)),
        )
        val vm = createVm()
        advanceUntilIdle()

        vm.openManageSheet()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.manageRules.isEmpty())
        assertTrue(vm.uiState.value.manageSheetOpen)

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.CategoryRuleChanged)
        advanceUntilIdle()

        // Gated on "sheet open", not "rules non-empty", so the first rule lands live.
        assertEquals(listOf("Bohrer"), vm.uiState.value.manageRules.map { it.displayName })
    }

    @Test
    fun `a rule WS event is ignored while the manage sheet is closed`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val vm = createVm()
        advanceUntilIdle()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.CategoryRuleChanged)
        advanceUntilIdle()

        // Sheet never opened → no wasted fetch of the per-list rules.
        coVerify(exactly = 0) { repository.getCategoryRules(any()) }
    }

    @Test
    fun `closeManageSheet clears the flag and drops the loaded categories and rules`() = vmTest {
        val baumarkt = list(id = "L9", name = "Baumarkt").copy(ownCategories = true)
        coEvery { repository.getLists() } returns Result.success(listOf(baumarkt))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.getCategories("L9") } returns
            Result.success(listOf(ShoppingCategoryDto("WERKZEUG", "Werkzeug", "🔧", 0, false, listId = "L9")))
        coEvery { repository.getCategoryRules("L9") } returns
            Result.success(listOf(ShoppingCategoryRuleDto("bohrer", "Bohrer", "WERKZEUG", "🛠️", listId = "L9")))
        val vm = createVm()
        advanceUntilIdle()

        vm.openManageSheet()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.manageCategories.isNotEmpty())
        assertTrue(vm.uiState.value.manageRules.isNotEmpty())

        vm.closeManageSheet()

        assertFalse(vm.uiState.value.manageSheetOpen)
        assertTrue(vm.uiState.value.manageCategories.isEmpty())
        assertTrue(vm.uiState.value.manageRules.isEmpty())
    }

    // --- Offline read-cache (#517) -------------------------------------------------------------

    @Test
    fun `cold start with no connection seeds the cached lists and items`() = vmTest {
        // The fetch fails (no signal) but a previous session cached the screen.
        coEvery { repository.getLists() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.getItems() } returns Result.failure(java.io.IOException("offline"))
        val cache = FakeSnapshotStore(
            ShoppingSnapshot(lists = listOf(list(id = "L1")), items = listOf(item(id = "1", name = "Milch"))),
        )

        val vm = createVm(snapshotStore = cache)
        advanceUntilIdle()

        // Shows the old state instead of an empty screen, and does not nag with a blocking error.
        assertEquals(listOf("L1"), vm.uiState.value.lists.map { it.id })
        assertEquals(listOf("Milch"), vm.uiState.value.items.map { it.name })
        assertFalse(vm.uiState.value.isLoading)
        assertNull("offline refresh over cached data is not surfaced as an error", vm.uiState.value.error)
    }

    @Test
    fun `a successful fetch wins over the cached snapshot`() = vmTest {
        // Cache holds a stale item; the server returns fresh data — the fresh data must win.
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "2", name = "Brot").copy(listId = "L1")))
        val cache = FakeSnapshotStore(
            ShoppingSnapshot(items = listOf(item(id = "1", name = "STALE").copy(listId = "L1"))),
        )

        val vm = createVm(snapshotStore = cache)
        advanceUntilIdle()

        assertEquals(listOf("Brot"), vm.uiState.value.items.map { it.name })
    }

    @Test
    fun `a successful load is mirrored into the cache`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1", name = "Milch").copy(listId = "L1")))
        val cache = FakeSnapshotStore()

        val vm = createVm(snapshotStore = cache)
        advanceUntilIdle()

        assertEquals(listOf("Milch"), cache.data?.items?.map { it.name })
        assertEquals(listOf("L1"), cache.data?.lists?.map { it.id })
    }

    @Test
    fun `an optimistic add is mirrored into the cache`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem("Brot", "L1", null, any()) } returns Result.success(item(id = "9", name = "Brot"))
        val cache = FakeSnapshotStore()

        val vm = createVm(snapshotStore = cache)
        advanceUntilIdle()

        vm.addItem("Brot")
        advanceUntilIdle()

        assertEquals(listOf("Brot"), cache.data?.items?.map { it.name })
    }

    @Test
    fun `an offline cold start does not overwrite the cache with an empty snapshot`() = vmTest {
        coEvery { repository.getLists() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.getItems() } returns Result.failure(java.io.IOException("offline"))
        val cached = ShoppingSnapshot(lists = listOf(list(id = "L1")), items = listOf(item(id = "1")))
        val cache = FakeSnapshotStore(cached)

        val vm = createVm(snapshotStore = cache)
        advanceUntilIdle()

        assertEquals("cache survives an offline launch", cached.items.map { it.id }, cache.data?.items?.map { it.id })
        assertEquals(cached.lists.map { it.id }, cache.data?.lists?.map { it.id })
    }

    // --- Offline add queue + connection banner ------------------------------------------------

    private fun offline() = Result.failure<Nothing>(java.io.IOException("Unable to resolve host"))

    @Test
    fun `an add while the server is unreachable keeps the item, marks it pending and shows the banner`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()

        val vm = createVm()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.serverUnreachable)

        vm.addItem("Brot")
        runCurrent()

        val shown = vm.uiState.value.items.single()
        assertEquals("c1", shown.id)
        assertEquals("Brot", shown.name)
        assertEquals("L1", shown.listId)
        assertTrue(vm.uiState.value.isPending("c1"))
        assertEquals(1, vm.uiState.value.visiblePendingCount)
        assertTrue(vm.uiState.value.serverUnreachable)
        assertNull("offline is not an error toast — the banner covers it", vm.uiState.value.error)
        assertEquals(listOf("c1"), addStore.data.map { it.id })
    }

    @Test
    fun `a WS reconnect sends the queued add with its client id, clears pending and the banner, no duplicate`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()

        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("200 g Mehl")
        runCurrent()
        assertTrue(vm.uiState.value.serverUnreachable)

        // Server is back; it stores the item under the client id.
        val created = item(id = "c1", name = "Mehl").copy(listId = "L1", quantity = "200 g")
        coEvery { repository.createItem("Mehl", "L1", "200 g", "c1") } returns Result.success(created)
        coEvery { repository.getItems() } returns Result.success(listOf(created))
        fireWsReconnect()
        advanceUntilIdle()

        coVerify(exactly = 2) { repository.createItem("Mehl", "L1", "200 g", "c1") }
        assertEquals(listOf("c1"), vm.uiState.value.items.map { it.id })
        assertFalse(vm.uiState.value.isPending("c1"))
        assertFalse(vm.uiState.value.serverUnreachable)
        assertTrue(addStore.data.isEmpty())

        // The WS echo of our own create upserts by id → still one row.
        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ItemCreated(created))
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.items.size)
    }

    @Test
    fun `a manual retry flushes the queued add`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        val created = item(id = "c1", name = "Brot").copy(listId = "L1")
        coEvery { repository.createItem("Brot", "L1", null, "c1") } returns Result.success(created)
        coEvery { repository.getItems() } returns Result.success(listOf(created))
        vm.retryPending()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isPending("c1"))
        assertFalse(vm.uiState.value.serverUnreachable)
    }

    @Test
    fun `a queued add survives a restart and syncs from the restored queue`() = vmTest {
        coEvery { repository.getLists() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.getItems() } returns Result.failure(java.io.IOException("offline"))
        addStore = FakeAddStore(listOf(PendingAdd(id = "old-1", name = "Eier", listId = "L1", createdAt = "2026-12-01T00:00:00Z")))
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()

        val vm = createVm()
        runCurrent()

        assertEquals(listOf("Eier"), vm.uiState.value.items.map { it.name })
        assertTrue(vm.uiState.value.isPending("old-1"))
        assertTrue(vm.uiState.value.serverUnreachable)

        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        val created = item(id = "old-1", name = "Eier").copy(listId = "L1")
        coEvery { repository.getItems() } returns Result.success(listOf(created))
        coEvery { repository.createItem("Eier", "L1", null, "old-1") } returns Result.success(created)
        fireWsReconnect()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isPending("old-1"))
        assertEquals(listOf("old-1"), vm.uiState.value.items.map { it.id })
        assertTrue(addStore.data.isEmpty())
    }

    @Test
    fun `a restored add merges with the read-cache instead of hiding it`() = vmTest {
        coEvery { repository.getLists() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.getItems() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        addStore = FakeAddStore(listOf(PendingAdd(id = "old-1", name = "Eier", listId = "L1", createdAt = "2026-12-01T00:00:00Z")))
        val cache = FakeSnapshotStore(ShoppingSnapshot(lists = listOf(list(id = "L1")), items = listOf(item(id = "1").copy(listId = "L1"))))

        val vm = createVm(snapshotStore = cache)
        runCurrent()

        assertEquals(setOf("old-1", "1"), vm.uiState.value.items.map { it.id }.toSet())
    }

    @Test
    fun `a background sync while an add is queued keeps the pending item`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1").copy(listId = "L1")))
        coEvery { repository.createItem(any(), any(), any(), any()) } returns Result.failure(RuntimeException("flaky"))
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        vm.refresh() // server list does not know c1 yet
        runCurrent()

        assertEquals(setOf("1", "c1"), vm.uiState.value.items.map { it.id }.toSet())
        assertTrue(vm.uiState.value.isPending("c1"))
    }

    @Test
    fun `an add whose POST landed but whose response was lost is dequeued by the next sync`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns Result.failure(java.net.SocketTimeoutException("timeout"))
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        // The server did store it under the client id.
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "c1", name = "Brot").copy(listId = "L1")))
        vm.refresh()
        runCurrent()

        assertFalse(vm.uiState.value.isPending("c1"))
        assertEquals(1, vm.uiState.value.items.size)
        assertTrue(addStore.data.isEmpty())
    }

    @Test
    fun `checking a still-queued add sends the create first and keeps the check`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        coEvery { repository.updateItem(any(), any()) } returns offline()
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()
        vm.toggleChecked(vm.uiState.value.items.single())
        runCurrent()
        coVerify(exactly = 0) { repository.updateItem(any(), any()) } // create still failing → check waits

        val created = item(id = "c1", name = "Brot").copy(listId = "L1")
        coEvery { repository.createItem("Brot", "L1", null, "c1") } returns Result.success(created)
        coEvery { repository.updateItem("c1", any()) } returns Result.success(created.copy(checked = true))
        coEvery { repository.getItems() } returns Result.success(listOf(created.copy(checked = true)))
        vm.retryPending()
        runCurrent()

        coVerify { repository.updateItem("c1", match { it.checked == true }) }
        assertTrue(vm.uiState.value.items.single().checked)
        assertFalse(vm.uiState.value.isPending("c1"))
    }

    @Test
    fun `deleting a queued add drops it without ever creating it`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        vm.deleteItem("c1")
        advanceUntilIdle() // queue now empty → backstop exits

        assertTrue(vm.uiState.value.items.isEmpty())
        assertTrue(addStore.data.isEmpty())
        coVerify(exactly = 1) { repository.createItem(any(), any(), any(), any()) } // only the first offline try
    }

    @Test
    fun `a terminal 4xx on a queued add drops it and surfaces the error`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val http400 = retrofit2.HttpException(
            retrofit2.Response.error<Any>(400, "{}".toResponseBody(null)),
        )
        coEvery { repository.createItem(any(), any(), any(), any()) } returns Result.failure(http400)
        val vm = createVm()
        advanceUntilIdle()

        vm.addItem("Brot")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.items.isEmpty())
        assertFalse(vm.uiState.value.isPending("c1"))
        assertNotNull(vm.uiState.value.error)
        assertFalse("the server answered → not unreachable", vm.uiState.value.serverUnreachable)
    }

    @Test
    fun `the connection banner appears on an unreachable load and clears on a successful sync`() = vmTest {
        coEvery { repository.getLists() } returns Result.failure(java.io.IOException("offline"))
        coEvery { repository.getItems() } returns Result.failure(java.io.IOException("offline"))
        val vm = createVm()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.serverUnreachable)

        coEvery { repository.getLists() } returns Result.success(emptyList())
        coEvery { repository.getItems() } returns Result.success(emptyList())
        vm.refresh()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.serverUnreachable)
    }

    private fun http(code: Int) = retrofit2.HttpException(retrofit2.Response.error<Any>(code, "{}".toResponseBody(null)))

    @Test
    fun `an HTTP error does not count as unreachable`() = vmTest {
        coEvery { repository.getItems() } returns Result.failure(http(503))
        val vm = createVm()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.serverUnreachable)
    }

    @Test
    fun `a queued add whose list was deleted meanwhile is re-filed into the remaining list`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1"), list(id = "L2")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot") // into active list L1
        runCurrent()

        // Back online: L1 was deleted by the partner while we were offline (missed WS frame).
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L2")))
        coEvery { repository.createItem("Brot", "L1", null, "c1") } returns Result.failure(http(400))
        val created = item(id = "c1", name = "Brot").copy(listId = "L2")
        coEvery { repository.createItem("Brot", "L2", null, "c1") } returns Result.success(created)
        coEvery { repository.getItems() } returns Result.success(listOf(created))
        vm.retryPending()
        advanceUntilIdle()

        assertEquals(listOf("L2"), vm.uiState.value.items.map { it.listId })
        assertFalse(vm.uiState.value.isPending("c1"))
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `a WS ListDeleted keeps queued adds of that list and re-files them`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1"), list(id = "L2")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        coEvery { repository.createItem(any(), any(), any(), any()) } returns offline()
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        wsEvents.emit(ShoppingWebSocketClient.WsEvent.ListDeleted(list(id = "L1")))
        runCurrent()

        val shown = vm.uiState.value.items.single()
        assertEquals("c1", shown.id)
        assertNull(shown.listId)
        assertNull(addStore.data.single().listId)
        assertEquals(listOf("c1"), vm.uiState.value.visibleItems.map { it.id }) // first list surfaces it
    }

    @Test
    fun `an edit made while the add's POST is in flight is kept and sent as a PUT`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.createItem("Brot", "L1", null, "c1") } coAnswers {
            gate.await()
            Result.success(item(id = "c1", name = "Brot").copy(listId = "L1"))
        }
        coEvery { repository.updateItem("c1", any()) } answers {
            val req = secondArg<UpdateShoppingItemRequest>()
            Result.success(item(id = "c1", name = req.name!!).copy(listId = "L1", quantity = req.quantity?.ifBlank { null }))
        }
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent() // POST in flight

        vm.updateItemDetails(vm.uiState.value.items.single(), "Vollkornbrot", "2", "", null)
        gate.complete(Unit)
        advanceUntilIdle()

        coVerify { repository.updateItem("c1", match { it.name == "Vollkornbrot" && it.quantity == "2" }) }
        assertEquals("Vollkornbrot", vm.uiState.value.items.single().name)
        assertFalse(vm.uiState.value.isPending("c1"))
    }

    @Test
    fun `a delete made while the add's POST is in flight is not undone by the create response`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(emptyList())
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.createItem("Brot", "L1", null, "c1") } coAnswers {
            gate.await()
            Result.success(item(id = "c1", name = "Brot").copy(listId = "L1"))
        }
        coEvery { repository.deleteItem("c1") } returns Result.success(Unit)
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        vm.deleteItem("c1")
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.items.isEmpty())
        coVerify(exactly = 2) { repository.deleteItem("c1") } // best-effort one + the post-create one
    }

    @Test
    fun `an add made while a check-off is being sent goes out in the same pass`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1").copy(listId = "L1")))
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.updateItem("1", any()) } coAnswers {
            gate.await()
            Result.success(item(id = "1", checked = true).copy(listId = "L1"))
        }
        coEvery { repository.createItem("Brot", "L1", null, "c1") } returns
            Result.success(item(id = "c1", name = "Brot").copy(listId = "L1"))
        val vm = createVm()
        advanceUntilIdle()
        vm.toggleChecked(vm.uiState.value.items.single())
        runCurrent() // check PUT in flight, holds the flush lock

        vm.addItem("Brot") // its own flush() loses the tryLock
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        coVerify(exactly = 1) { repository.createItem("Brot", "L1", null, "c1") }
        assertFalse(vm.uiState.value.isPending("c1"))
    }

    @Test
    fun `an add stuck on a 5xx does not hold back check-offs of existing items`() = vmTest {
        coEvery { repository.getLists() } returns Result.success(listOf(list(id = "L1")))
        coEvery { repository.getItems() } returns Result.success(listOf(item(id = "1").copy(listId = "L1")))
        coEvery { repository.createItem(any(), any(), any(), any()) } returns Result.failure(http(503))
        coEvery { repository.updateItem("1", any()) } returns Result.success(item(id = "1", checked = true).copy(listId = "L1"))
        val vm = createVm()
        advanceUntilIdle()
        vm.addItem("Brot")
        runCurrent()

        vm.toggleChecked(vm.uiState.value.items.first { it.id == "1" })
        runCurrent()

        coVerify { repository.updateItem("1", match { it.checked == true }) }
        assertFalse(vm.uiState.value.isPending("1"))
        assertTrue(vm.uiState.value.isPending("c1"))
    }
}
