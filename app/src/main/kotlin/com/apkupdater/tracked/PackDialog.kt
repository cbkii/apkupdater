package com.apkupdater.tracked

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PackDialog(book: Book, targets: Set<String>, dismiss: () -> Unit, stage: (Book) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val epoch by Policies.epoch.collectAsState()
    val opened = remember { epoch }
    val pkg = targets.singleOrNull()
    var incoming by remember { mutableStateOf<SourcePack?>(null) }
    var bindings by remember { mutableStateOf(emptyMap<String,String>()) }
    var diff by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var restrictions by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf("") }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            status = "Reading source pack…"
            runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { input ->
                        val buf = CharArray(16385)
                        var n = 0
                        while (n < buf.size) {
                            val count = input.read(buf,n,buf.size-n)
                            if (count < 0) break
                            require(count > 0)
                            n += count
                        }
                        SourcePack.parse(String(buf,0,n))
                    }
                }
            }.onSuccess { incoming = it; bindings = emptyMap(); status = "" }
                .onFailure { status = "Select a valid v1 source pack. Private policies belong in Tools." }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && exporting.isNotEmpty()) scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt"))
                        .bufferedWriter().use { it.write(exporting) }
                }
                "Source pack saved."
            }.getOrDefault("Could not save. Choose another folder.")
        }
    }
    val pack = incoming
    val preview = remember(pack, bindings, book, targets, epoch) {
        if (opened != epoch) null else runCatching { pack?.merge(book, targets, bindings) }.getOrNull()
    }
    val changed = remember(preview) { targets.filter { book.apps[it] != preview?.apps?.get(it) } }
    val pins = remember(book, targets) {
        targets.count { book.rules(it).any { r -> r.exclusive.isNotEmpty() || r.favourite.isNotEmpty() } }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Source pack") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if (status.isNotBlank()) Text(status)
                if (opened != epoch) Text("Sources changed. Reopen the pack.",color=MaterialTheme.colorScheme.error)
                else if (pack == null) {
                    Text("Reuse priorities without sharing app names, channel IDs, account details or history.")
                    OutlinedButton(onClick={load.launch(arrayOf("*/*"))}) { Text("Preview a pack") }
                    if (pkg != null) {
                        HorizontalDivider()
                        Text("Export this app’s order")
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(restrictions,{ restrictions = it })
                            Text("Include sources excluded by app or group rules")
                        }
                        Text("Restrictions are exported as exclusions. Global switches, pins and channel identities stay here.")
                        val numbered = book.priority(pkg).filter { it in Channels.names }
                        numbered.forEachIndexed { i, id -> Text("Channel ${i+1} · ${displayName(id)}") }
                        TextButton(onClick={
                            exporting = SourcePack.from(book,pkg,restrictions).encode()
                            save.launch("APKUpdater-Sources-v1.json")
                        }) { Text("Export pack") }
                    }
                } else {
                    Text("Only these ${targets.size} selected apps. No new sources are enabled.")
                    Text("Order · bind optional slots to existing channels")
                    pack.order.forEachIndexed { index, key ->
                        val suffix = if (key in pack.exclude) " · exclude" else ""
                        if (key in pack.slots) {
                            val labels = Channels.names.keys.filter { it !in bindings.values || it == bindings[key] }
                                .associateBy { displayName(it)+" · "+it.substringAfter(":") }
                            val skip = "Unassigned"
                            val current = labels.entries.find { it.value == bindings[key] }?.key ?: skip
                            Choices(listOf(skip)+labels.keys, current, "${index+1}. $key$suffix") { value ->
                                diff = 0
                                bindings = if (value == skip) bindings-key else bindings+(key to labels.getValue(value))
                            }
                        } else Text("${index+1}. ${displayName(key)}$suffix")
                    }
                    if (preview == null) Text("Bind every excluded channel or check policy limits.")
                    else {
                        Text("${changed.size} changed · $pins pinned or preferred kept")
                        if (changed.isNotEmpty()) {
                            val p = changed[diff.coerceIn(0,changed.lastIndex)]
                            if (changed.size > 1) Row(verticalAlignment=Alignment.CenterVertically) {
                                TextButton(enabled=diff>0,onClick={diff--}) { Text("Back") }
                                Text("${diff+1} / ${changed.size}")
                                TextButton(enabled=diff<changed.lastIndex,onClick={diff++}) { Text("Next") }
                            }
                            val managed = p in Policies.managed
                            val before = book.sources(p,managed).filter { it in Policies.available() }
                            val after = preview.sources(p,managed).filter { it in Policies.available() }
                            Text(p,style=MaterialTheme.typography.labelLarge)
                            val old = book.priority(p)
                            val next = preview.priority(p)
                            for ((idx,key) in next.withIndex()) {
                                val label = displayName(key)
                                if (key in before && key !in after) Text("Exclude · $label")
                                else if (old.indexOf(key) != idx) Text("${old.indexOf(key)+1} → ${idx+1} · $label")
                            }
                            if (before == after) Text("Effective sources unchanged.")
                        }
                        Text("Review the draft before Save. Reset discards edits.")
                    }
                }
            }
        },
        confirmButton = {
            if (preview != null) TextButton(enabled=changed.isNotEmpty(),onClick={stage(preview)}) { Text("Use in draft") }
        },
        dismissButton = { TextButton(onClick=dismiss) { Text("Close") } }
    )
}
