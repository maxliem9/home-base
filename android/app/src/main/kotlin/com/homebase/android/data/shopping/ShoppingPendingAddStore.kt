package com.homebase.android.data.shopping

import android.content.Context
import com.homebase.android.data.model.ShoppingItemDto
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One shopping item the user added while the server was unreachable (e.g. VPN/Tailscale off).
 *
 * [id] is generated on the device and sent with the POST: the backend treats a replay with a known id
 * as idempotent, so retrying an add whose response got lost never creates a duplicate. [listId] is
 * null only when no list existed yet — the flush then auto-creates the default list first (#181).
 */
@JsonClass(generateAdapter = true)
data class PendingAdd(
    val id: String,
    val name: String,
    val quantity: String? = null,
    val listId: String? = null,
    val createdAt: String,
) {
    /** The optimistic row shown (with the pending marker) until the server confirms the add. */
    fun toOptimisticItem(): ShoppingItemDto = ShoppingItemDto(
        id = id,
        name = name,
        listId = listId,
        checked = false,
        createdBy = "",
        createdAt = createdAt,
        quantity = quantity,
    )
}

/**
 * Durable, ordered store for the offline add queue — the "add" twin of [ShoppingPendingStore]. An item
 * typed in a dead zone must survive process death and be sent once the server is reachable again.
 */
interface ShoppingPendingAddStore {
    suspend fun load(): List<PendingAdd>
    suspend fun save(pending: List<PendingAdd>)
}

/**
 * [ShoppingPendingAddStore] over a private SharedPreferences file holding the list as one Moshi JSON
 * array. Same conventions as [SharedPrefsShoppingPendingStore]: IO off-main, a corrupt value starts
 * clean instead of crashing.
 */
class SharedPrefsShoppingPendingAddStore(
    context: Context,
    moshi: Moshi,
) : ShoppingPendingAddStore {

    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    private val adapter = moshi.adapter<List<PendingAdd>>(
        Types.newParameterizedType(List::class.java, PendingAdd::class.java),
    )

    override suspend fun load(): List<PendingAdd> = withContext(Dispatchers.IO) {
        val raw = prefs.getString(KEY, null) ?: return@withContext emptyList()
        runCatching { adapter.fromJson(raw) }.getOrNull() ?: emptyList()
    }

    override suspend fun save(pending: List<PendingAdd>) = withContext(Dispatchers.IO) {
        prefs.edit().apply {
            if (pending.isEmpty()) remove(KEY) else putString(KEY, adapter.toJson(pending))
        }.commit()
        Unit
    }

    private companion object {
        const val PREFS_NAME = "homebase_shopping_pending_adds"
        const val KEY = "adds"
    }
}
