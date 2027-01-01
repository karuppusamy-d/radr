package net.techbuz.ridehud.data.packing

import android.content.Context
import androidx.annotation.StringRes
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.storage.JsonFileStore
import net.techbuz.ridehud.data.storage.cleanLine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

// The names are written to disk.
enum class PackingDefault(@StringRes val labelRes: Int) {
    HELMET(R.string.packing_item_helmet),
    GLOVES(R.string.packing_item_gloves),
    LIGHTS(R.string.packing_item_lights),
    SPARE_TUBE(R.string.packing_item_tube),
    MULTI_TOOL(R.string.packing_item_multitool),
    PUMP(R.string.packing_item_pump),
    WATER(R.string.packing_item_water),
    LOCK(R.string.packing_item_lock),
    RAIN_GEAR(R.string.packing_item_rain),
    POWER(R.string.packing_item_power),
    KEYS(R.string.packing_item_keys),
    CLOTHES(R.string.packing_item_clothes),
    LUNCH(R.string.packing_item_lunch),
    PAPERS(R.string.packing_item_papers),
    TOOL_KIT(R.string.packing_item_toolkit),
    FIRST_AID(R.string.packing_item_firstaid),
    STRAPS(R.string.packing_item_straps),
    CHAIN_LUBE(R.string.packing_item_chain),
    WARM_LAYER(R.string.packing_item_warm),
    ;

    companion object {
        fun of(id: String): PackingDefault? = entries.firstOrNull { it.name == id }
    }
}

// The names are written to disk.
enum class PackingKind(@StringRes val titleRes: Int, private val defaults: List<PackingDefault>) {
    CYCLING(
        R.string.packing_kind_cycling,
        listOf(
            PackingDefault.HELMET, PackingDefault.GLOVES, PackingDefault.LIGHTS, PackingDefault.SPARE_TUBE,
            PackingDefault.MULTI_TOOL, PackingDefault.PUMP, PackingDefault.WATER, PackingDefault.LOCK,
        ),
    ),
    COMMUTING(
        R.string.packing_kind_commuting,
        listOf(
            PackingDefault.HELMET, PackingDefault.LIGHTS, PackingDefault.RAIN_GEAR, PackingDefault.LOCK,
            PackingDefault.KEYS, PackingDefault.POWER, PackingDefault.CLOTHES, PackingDefault.LUNCH,
        ),
    ),
    TOURING(
        R.string.packing_kind_touring,
        listOf(
            PackingDefault.HELMET, PackingDefault.GLOVES, PackingDefault.PAPERS, PackingDefault.RAIN_GEAR, PackingDefault.WARM_LAYER, PackingDefault.WATER,
            PackingDefault.TOOL_KIT, PackingDefault.FIRST_AID, PackingDefault.STRAPS, PackingDefault.CHAIN_LUBE, PackingDefault.POWER,
        ),
    ),
    ;

    val original: List<PackingItem> get() = defaults.map { PackingItem(it.name) }
}

// A null label is one of our own items, named in whatever language the app has now.
@Serializable
data class PackingItem(val id: String, val label: String? = null, val checked: Boolean = false) {
    fun name(context: Context): String = label ?: PackingDefault.of(id)?.let { context.getString(it.labelRes) }.orEmpty()
}

// Holds only the lists the rider changed.
@Serializable
data class PackingLists(val version: Int = 1, val changed: Map<String, List<PackingItem>> = emptyMap()) {
    fun of(kind: PackingKind): List<PackingItem> = changed[kind.name] ?: kind.original
}

class PackingListStore(
    file: File,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val store = JsonFileStore(file, PackingLists.serializer(), PackingLists(), io) { read ->
        read.copy(changed = read.changed.mapValues { (_, items) -> items.filter { it.label?.isNotBlank() ?: (PackingDefault.of(it.id) != null) }.distinctBy { it.id }.take(MAX_ITEMS) })
    }

    val lists: StateFlow<PackingLists> get() = store.value

    suspend fun load() = store.load()

    suspend fun add(kind: PackingKind, label: String) {
        val name = cleanLabel(label)
        if (name.isNotEmpty()) edit(kind) { items -> if (items.size >= MAX_ITEMS) items else items + PackingItem(idGenerator(), name) }
    }

    suspend fun rename(kind: PackingKind, id: String, label: String) {
        val name = cleanLabel(label)
        if (name.isNotEmpty()) edit(kind) { items -> items.map { if (it.id == id) it.copy(label = name) else it } }
    }

    suspend fun remove(kind: PackingKind, id: String) = edit(kind) { items -> items.filterNot { it.id == id } }

    suspend fun setChecked(kind: PackingKind, id: String, checked: Boolean) = edit(kind) { items -> items.map { if (it.id == id) it.copy(checked = checked) else it } }

    suspend fun uncheckAll(kind: PackingKind) = edit(kind) { items -> items.map { it.copy(checked = false) } }

    suspend fun reset(kind: PackingKind) = store.update { it.copy(changed = it.changed - kind.name) }

    private suspend fun edit(kind: PackingKind, change: (List<PackingItem>) -> List<PackingItem>) = store.update { lists ->
        val before = lists.of(kind)
        val after = change(before)
        if (after == before) lists else lists.copy(changed = lists.changed + (kind.name to after))
    }

    companion object {
        const val MAX_ITEMS = 100
        const val MAX_LABEL_CHARS = 60
        private const val FILE_NAME = "packing_lists.json"

        fun cleanLabel(label: String): String = label.cleanLine(MAX_LABEL_CHARS)
    }
}
