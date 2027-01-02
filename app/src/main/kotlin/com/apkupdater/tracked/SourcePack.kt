package com.apkupdater.tracked

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

// A recipe, never a backup. The vocabulary contains no application or account identifiers.
internal data class SourcePack(val order: List<String>, val exclude: List<String> = emptyList()) {
    val slots get() = order.filter { it.startsWith("channel-") }

    private fun checked(): SourcePack {
        require(order.isNotEmpty() && order.size <= 100 && order.distinct() == order)
        require(order.all { it in portable || slot.matches(it) })
        require(exclude.distinct() == exclude && order.containsAll(exclude))
        return this
    }

    fun encode(): String {
        checked()
        return PolicyCodec.gson.toJson(linkedMapOf(
            "format" to "apkupdater.sources", "version" to 1,
            "order" to order, "exclude" to exclude
        ))
    }

    // Empty priority slots are deliberately inert. Never drop an unbound exclusion.
    fun merge(book: Book, targets: Set<String>, bindings: Map<String,String>): Book {
        checked()
        require(targets.isNotEmpty() && bindings.keys.all { it in slots })
        require(bindings.values.all { it in Channels.names } &&
            bindings.values.distinct().size == bindings.size)
        val disabled = exclude.map { if (it in slots) bindings.getValue(it) else it }.toSet()
        val desired = order.mapNotNull { if (it in slots) bindings[it] else it }
        val overrides = book.apps.toMutableMap()
        for (pkg in targets) {
            val chain = book.rules(pkg)
            // Preserve pins and explicit edition choices, even in a bulk selection.
            if (chain.any { it.favourite.isNotEmpty() || it.exclusive.isNotEmpty() }) continue
            val old = book.apps[pkg] ?: Rule()
            val before = book.priority(pkg)
            val next = desired.filter { it in before }.iterator()
            val sorted = before.map { if (it in desired) next.next() else it }
            if (sorted == before && old.deny.containsAll(disabled)) continue
            // Slotting leaves unmentioned sources at their current positions.
            overrides[pkg] = old.copy(
                order = if (sorted == before) old.order else sorted + old.order.filterNot { it in before },
                deny = old.deny + disabled, sourceOverrides = old.sourceOverrides - disabled
            )
        }
        return book.copy(apps = overrides).validate()
    }

    companion object {
        private val portable = stores + listOf("RockMods", "Mod asset", "Direct asset", "Project")
        private val slot = Regex("channel-([1-9]|[1-7][0-9]|80)")

        fun from(book: Book, pkg: String, restrictions: Boolean): SourcePack {
            val keys = book.priority(pkg).filter { it in portable || it in Channels.names }
            val names = keys.filter { it in Channels.names }.mapIndexed { i, s ->
                s to "channel-${i+1}"
            }.toMap()
            // Resolve mode and group rules without copying local global switches or pins.
            val excluded = if (restrictions) {
                val groups = book.groups.mapValues { (_, g) -> g.copy(rule=g.rule.copy(exclusive="")) }
                val local = book.apps[pkg] ?: Rule()
                val unpacked = Book(groups=groups, apps=mapOf(pkg to local.copy(exclusive="")), individual=true)
                keys.toSet() - unpacked.sources(pkg).toSet()
            } else emptySet()
            return SourcePack(keys.map { names[it] ?: it },
                keys.filter { it in excluded }.map { names[it] ?: it }).checked()
        }

        fun parse(text: String): SourcePack {
            require(text.length <= 16384)
            val reader = JsonReader(StringReader(text)).apply { strictness = Strictness.STRICT }
            fun strings(): List<String> {
                reader.beginArray()
                val result = mutableListOf<String>()
                while (reader.hasNext()) {
                    require(result.size < 100 && reader.peek() == JsonToken.STRING)
                    result.add(reader.nextString())
                }
                reader.endArray()
                return result
            }
            reader.beginObject()
            val fields = mutableSetOf<String>()
            var order = emptyList<String>()
            var exclude = emptyList<String>()
            while (reader.hasNext()) {
                val name = reader.nextName()
                require(fields.add(name))
                when (name) {
                    "format" -> require(reader.peek() == JsonToken.STRING && reader.nextString() == "apkupdater.sources")
                    "version" -> require(reader.peek() == JsonToken.NUMBER && reader.nextString() == "1")
                    "order" -> order = strings()
                    "exclude" -> exclude = strings()
                    else -> error("Unsupported field")
                }
            }
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT && fields.size == 4)
            return SourcePack(order, exclude).checked()
        }
    }
}
