package com.example.frogreader.ui.discover

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.secureUrl
import com.example.frogreader.data.online.repository.ProviderManager
import java.util.UUID

@Composable
internal fun SourceSettings(vm: DiscoverViewModel, settings: OnlineSettings, providers: ProviderManager) {
    var address by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val order = providers.all.map { it.info.id }
    fun move(index: Int, target: Int) {
        val changed = order.toMutableList()
        changed.add(target, changed.removeAt(index))
        vm.save(settings.copy(order = changed))
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Online discovery", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Switch(settings.enabled, { vm.save(settings.copy(enabled = it)) })
            }
            Text("Searches and cover requests contact enabled catalogs. Turning this off pauses downloads. Your library stays offline.")
        }
        item { Text("Search order", style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(providers.all, key = { _, provider -> provider.info.id }) { index, provider ->
            val id = provider.info.id
            val custom = settings.catalogs.find { it.id == id }
            Card(shape = MaterialTheme.shapes.large) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(provider.info.name, Modifier.weight(1f))
                    IconButton({ move(index, index - 1) }, enabled = index > 0) { Icon(Icons.Rounded.ArrowUpward, "Move up") }
                    IconButton({ move(index, index + 1) }, enabled = index < order.lastIndex) {
                        Icon(Icons.Rounded.ArrowDownward, "Move down")
                    }
                    Switch(id !in settings.disabled, { enabled ->
                        vm.save(settings.copy(disabled = if (enabled) settings.disabled - id else settings.disabled + id))
                    })
                }
                if (custom != null) Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(secureUrl(custom.url)?.host.orEmpty(), Modifier.weight(1f))
                    IconButton({
                        vm.save(settings.copy(catalogs = settings.catalogs - custom, order = order - id,
                            disabled = settings.disabled - id))
                    }) { Icon(Icons.Rounded.Delete, "Remove catalog") }
                }
                if (id == "google" && id !in settings.disabled) Column(Modifier.padding(12.dp)) {
                    OutlinedTextField(key, { key = it.trim() }, label = { Text("API key for this session") },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    TextButton({ vm.configureKey(key); key = "" }) {
                        Text(if (providers.provider(id) == null) "Use key" else "Change or clear key")
                    }
                }
            }
        }
        item {
            Text("Personal OPDS feed", style = MaterialTheme.typography.titleMedium)
            Text("Use a trusted HTTPS Atom feed or a search URL with {searchTerms}. The address is saved on this device.")
            OutlinedTextField(name, { name = it.take(64) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            OutlinedTextField(address, { address = it.trim().take(2048) }, Modifier.fillMaxWidth(),
                label = { Text("HTTPS address") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button({
                val catalog = Catalog("custom-${UUID.randomUUID()}", name.trim(), address)
                vm.save(settings.copy(catalogs = settings.catalogs + catalog))
                address = ""
                name = ""
            }, enabled = name.isNotBlank() && secureUrl(address) != null && settings.catalogs.size < 12) {
                Text("Add catalog")
            }
        }
        item { OutlinedButton(vm::clearHistory) { Text("Clear searches and recently viewed") } }
    }
}
