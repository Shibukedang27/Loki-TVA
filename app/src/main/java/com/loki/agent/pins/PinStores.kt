package com.loki.agent.pins

import android.content.Context
import java.io.File

/** Products and the pin queue, each a JSON file in the app's private storage. */
class ProductStore(context: Context) {
    private val file = File(context.filesDir, "products.json")
    val photoDir = File(context.filesDir, "products").apply { mkdirs() }

    @Synchronized fun all(): List<Product> = if (file.exists()) Product.listFromJson(file.readText()) else emptyList()
    @Synchronized fun save(list: List<Product>) = file.writeText(Product.listToJson(list))
    @Synchronized fun upsert(p: Product) = save(all().filterNot { it.id == p.id } + p)
    @Synchronized fun remove(id: String) {
        all().firstOrNull { it.id == id }?.photo?.let { if (it.startsWith(photoDir.path)) File(it).delete() }
        save(all().filterNot { it.id == id })
    }
    @Synchronized fun markPinned(id: String, at: Long) = save(all().map { if (it.id == id) it.copy(lastPinned = at) else it })
}

class PinStore(context: Context) {
    private val file = File(context.filesDir, "pins.json")
    val imageDir = File(context.filesDir, "pins").apply { mkdirs() }

    @Synchronized fun all(): List<PinItem> = if (file.exists()) PinItem.listFromJson(file.readText()) else emptyList()
    @Synchronized fun save(list: List<PinItem>) {
        val keep = list.map { it.image }.toSet()
        imageDir.listFiles()?.filter { it.path !in keep && System.currentTimeMillis() - it.lastModified() > 3_600_000L }?.forEach { it.delete() }
        file.writeText(PinItem.listToJson(list))
    }
    @Synchronized fun add(items: List<PinItem>) = save(all() + items)
    @Synchronized fun update(id: String, f: (PinItem) -> PinItem) = save(all().map { if (it.id == id) f(it) else it })
    @Synchronized fun get(id: String) = all().firstOrNull { it.id == id }
}
