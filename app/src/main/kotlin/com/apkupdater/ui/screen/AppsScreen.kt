package com.apkupdater.ui.screen

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.foundation.lazy.grid.items
import com.apkupdater.R
import com.apkupdater.data.ui.AppsUiState
import com.apkupdater.ui.component.DefaultErrorScreen
import com.apkupdater.ui.component.LoadingGrid
import com.apkupdater.ui.component.TvInstalledGrid
import com.apkupdater.ui.component.TvTextField
import com.apkupdater.ui.component.TvInstalledItem
import com.apkupdater.ui.theme.statusBarColor
import com.apkupdater.ui.component.TvIconButton
import com.apkupdater.data.ui.AppInstalled
import com.apkupdater.data.ui.AppsSort
import com.apkupdater.data.ui.orderedBy
import com.apkupdater.util.openAppInfo
import com.apkupdater.viewmodel.AppsViewModel
import org.koin.androidx.compose.koinViewModel


import com.apkupdater.tracked.*
import androidx.compose.material3.*
@Composable
fun AppsScreen(
    viewModel:AppsViewModel=koinViewModel(),
    onFindUpdates:(AppInstalled)->Unit={}
){
    val state by viewModel.state().collectAsStateWithLifecycle()
    val context=LocalContext.current
    val query by viewModel.query.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val sort by viewModel.sortOrder.collectAsStateWithLifecycle()
    val revision by Policies.epoch.collectAsStateWithLifecycle()
    val inventory=(state as? AppsUiState.Success)?.apps.orEmpty()
    val sourceInfo=remember(inventory,revision){
        val matches=if(inventory.isNotEmpty())viewModel.matching() else emptySet()
        inventory.associate { app ->
            val pkg=app.packageName
            val rules=Policies.book.rules(pkg)
            val allowed=Policies.configured(pkg)
            val tags=buildSet {
                if(pkg in Policies.managed || rules.isNotEmpty())add("Restricted") else add("Default")
                if(allowed.isEmpty() || !Policies.active(pkg) && !Policies.ignored(pkg))add("Paused")
                if(pkg in Policies.managed && pkg !in matches)add("Unmatched")
                if(pkg in Policies.book.apps)add("Custom")
                if(Policies.book.groups.values.any {pkg in it.packages})add("Group")
                if("Play" !in allowed)add("No Play")
                addAll(rules.map{it.mode})
            }
            pkg to (allowed to tags)
        }
    }
    val apps=remember(inventory,query,filter,sort,revision){
        inventory.map{it.copy(ignored=Policies.ignored(it.packageName))}.filter {
            val (allowed,tags)=sourceInfo.getValue(it.packageName)
            filter.matches(it,query,allowed,tags)
        }.orderedBy(AppsSort.from(sort))
    }
    val visible=remember(apps){apps.mapTo(linkedSetOf()){it.packageName}}
    var selecting by remember { mutableStateOf(false) }
    var selection by remember {mutableStateOf(emptySet<String>())}
    val selected=selection.intersect(visible)
    var edit by remember { mutableStateOf(emptySet<String>()) }
    var more by remember {mutableStateOf(false)}
    fun clear(){selection=emptySet();selecting=false}
    fun change(next:AppFilter){selection=emptySet();viewModel.filter.value=next}
    fun reset(){change(AppFilter());viewModel.query.value="";more=false;clear()}
    fun toggle(pkg:String){selection=if(pkg in selected)selected-pkg else selected+pkg}
    androidx.activity.compose.BackHandler(selecting){clear()}
    if(edit.isNotEmpty()) SourceOrderDialog(edit,if(edit.size==1)apps.firstOrNull{it.packageName in edit}?.name.orEmpty() else "${edit.size} apps",
        onClose={edit=emptySet()})
    Column {
        AppsTopBar(viewModel,selecting,{if(selecting)clear() else selecting=true},{reset()})
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)){
            TvTextField(value=query,onValueChange={selection=emptySet();viewModel.query.value=it},
                placeholder={Text("Search apps or packages")},leadingIcon=Icons.Filled.Search,modifier=Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    AppFilterChip(filter==AppFilter(),"All"){change(AppFilter())}
                    AppFilterChip(filter.tracked==true,"Tracked"){change(filter.copy(tracked=if(filter.tracked==true)null else true))}
                    AppFilterChip(filter.tracked==false,"Ignored"){change(filter.copy(tracked=if(filter.tracked==false)null else false))}
                }
                val n=listOf(filter.system!=null,filter.disabled,filter.store,filter.source!="",filter.policy!="").count{it}
                TextButton(onClick={more=!more}){Text(if(more)"Less" else if(n>0)"Filters · $n" else "Filters")}
            }
            if(more){
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    AppFilterChip(filter.system==true,"System"){change(filter.copy(system=if(filter.system==true)null else true))}
                    AppFilterChip(filter.system==false,"User"){change(filter.copy(system=if(filter.system==false)null else false))}
                    AppFilterChip(filter.disabled,"Disabled"){change(filter.copy(disabled=!filter.disabled))}
                    AppFilterChip(filter.store,"Store"){change(filter.copy(store=!filter.store))}
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    FilterChoice("Source",providers,filter.source){change(filter.copy(source=it))}
                    FilterChoice("Policy",listOf("Default","Restricted","Group","Custom","No Play","Paused","Unmatched","standard","developer","modified","selected"),filter.policy){change(filter.copy(policy=it))}
                }
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("${apps.size} of ${inventory.size}"+if(selecting)" · ${selected.size} selected" else " apps",
                    Modifier.weight(1f).padding(vertical=6.dp),style=MaterialTheme.typography.bodyMedium)
                if(selecting)TextButton(onClick={selection=if(selected==visible)emptySet() else visible}){
                    Text(if(selected==visible)"Deselect all" else "Select all ${visible.size}")
                }
            }
            if(selecting) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Button(enabled=selected.isNotEmpty(),onClick={Policies.track(selected,true);clear()}){Text("Track")}
                OutlinedButton(enabled=selected.isNotEmpty(),onClick={Policies.track(selected,false);clear()}){Text("Ignore")}
                TextButton(enabled=selected.isNotEmpty(),onClick={edit=selected}){Text("Sources")}
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()){
            when {
                state is AppsUiState.Loading -> LoadingGrid()
                state is AppsUiState.Error -> DefaultErrorScreen()
                apps.isEmpty() -> TextButton(onClick={reset()},modifier=Modifier.align(Alignment.Center)){Text("No matches · Reset filters")}
                else -> androidx.compose.runtime.key(filter,query,sort){
                    TvInstalledGrid {
                        items(apps,key={it.packageName}){app->
                            TvInstalledItem(app,onIgnore={Policies.track(setOf(it),app.ignored)},
                                onOpenInfo={context.openAppInfo(it)},onFindUpdates=onFindUpdates,
                                selected=if(selecting)app.packageName in selected else null,onSelect={toggle(app.packageName)})
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun FilterChoice(title:String,options:List<String>,selected:String,onChange:(String)->Unit){
    var open by remember {mutableStateOf(false)}
    Box {
        OutlinedButton(onClick={open=true}){Text("$title · "+if(selected.isBlank())"Any" else displayName(selected))}
        DropdownMenu(expanded=open,onDismissRequest={open=false}){
            (listOf("")+options).forEach {v->
                DropdownMenuItem(text={Text(if(v.isBlank())"Any" else displayName(v))},onClick={open=false;onChange(v)})
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppFilterChip(
	selected: Boolean,
	label: String,
	onClick: () -> Unit
) = FilterChip(
	selected = selected,
	onClick = onClick,
	label = { Text(label) },
	leadingIcon = if (selected) {
		{ Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) }
	} else null
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppsTopBar(viewModel: AppsViewModel,selecting:Boolean,toggle:()->Unit,reset:()->Unit) = TopAppBar(
	title = { Text(stringResource(R.string.tab_apps)) },
	colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.statusBarColor()),
	navigationIcon = {
		Box(Modifier.minimumInteractiveComponentSize().size(40.dp), Alignment.Center) {
			Icon(Icons.Filled.Apps, null)
		}
	},
	actions = {
        TextButton(onClick=reset){Text("Reset")}
        TextButton(onClick=toggle){Text(if(selecting)"Done" else "Select")}
        AppsSortAction(viewModel)
    }
)

/**
 * The order the list is in, as a menu rather than another chip.
 *
 * The filter bar below is already four chips wide and scrolls; sorting is a single choice out of
 * three, which is what a menu is for, and it belongs with the title rather than among controls
 * that all mean "show fewer apps".
 */
@Composable
fun AppsSortAction(viewModel: AppsViewModel) {
	var open by remember { mutableStateOf(false) }
	val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
	Box {
		TvIconButton(onClick = { open = true }) {
			Icon(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.sort_cd))
		}
		DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
			AppsSort.entries.forEach { sort ->
				DropdownMenuItem(
					text = { Text(stringResource(sort.labelRes)) },
					onClick = {
						viewModel.onSortOrderChange(sort.ordinal)
						open = false
					},
					leadingIcon = {
						// The tick marks the current order; an empty box of the same width keeps
						// every label starting on the same vertical line.
						Box(Modifier.size(24.dp), Alignment.Center) {
							if (sort.ordinal == sortOrder) {
								Icon(Icons.Filled.Check, null, Modifier.size(20.dp))
							}
						}
					}
				)
			}
		}
	}
}

@Composable
fun AppsScreenError() = DefaultErrorScreen()
