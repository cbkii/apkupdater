package com.apkupdater.ui.screen

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material.icons.filled.FileOpen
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
    nativeUpdates:Set<String> = emptySet(),
    updates:com.apkupdater.viewmodel.UpdatesViewModel?=null,
    checkOne:(suspend (String)->String)?=null,
    seeUpdates:(()->Unit)?=null,
    onFindUpdates:(AppInstalled)->Unit={}
){
    val state by viewModel.state().collectAsStateWithLifecycle()
    val context=LocalContext.current
    val query by viewModel.query.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val sort by viewModel.sortOrder.collectAsStateWithLifecycle()
    val revision by Policies.epoch.collectAsStateWithLifecycle()
    val inventory=(state as? AppsUiState.Success)?.apps.orEmpty()
    val store=remember{Tracked(context)}
    val index=remember(inventory,revision,nativeUpdates){
        val offers=store.cache()?.items.orEmpty().groupBy{it.pkg}
        inventory.associate{it.packageName to appTags(it,offers[it.packageName].orEmpty(),store,nativeUpdates)}
    }
    val apps=remember(index,query,filter,sort,revision){
        inventory.filter{
            (query.isBlank() || it.name.contains(query.trim(),true) || it.packageName.contains(query.trim(),true)) &&
                filter.accepts(index.getValue(it.packageName))
        }.map{it.copy(ignored=Policies.ignored(it.packageName))}.orderedBy(AppsSort.from(sort))
    }
    val setSaver=listSaver<Set<String>,String>(save={it.toList()},restore={it.toSet()})
    var collapsed by rememberSaveable(filter.group,stateSaver=setSaver){mutableStateOf(emptySet<String>())}
    var detail by rememberSaveable {mutableStateOf("")}
    if(detail.isNotEmpty()){
        val app=inventory.firstOrNull{it.packageName==detail}
        SourceSheet(detail,updates=updates,checkOne=checkOne,seeUpdates=seeUpdates,find=app?.let{{detail="";onFindUpdates(it)}}){detail=""}
    }
    val sections=remember(apps,index,filter.group){
        if(filter.group in setOf("Smart groups","Groups","On-device access"))apps.flatMap { app->
            index.getValue(app.packageName).getValue(filter.group).map{it to app}
        }.groupBy({it.first},{it.second}).toSortedMap()
        else apps.groupBy{a->if(filter.group.isEmpty())"" else index.getValue(a.packageName)[filter.group].orEmpty()
            .map{tagName(it)}.sorted().joinToString(" · ").ifEmpty{"None"}}
    }
    val visible=remember(apps){apps.mapTo(linkedSetOf()){it.packageName}}
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable(stateSaver=setSaver) {mutableStateOf(emptySet<String>())}
    val selected=selection.intersect(visible)
    var edit by remember { mutableStateOf(emptySet<String>()) }
    var more by remember {mutableStateOf(false)}
    fun clear(){selection=emptySet();selecting=false}
    fun change(next:Facets){selection=emptySet();viewModel.filter.value=next}
    fun reset(){change(Facets());viewModel.query.value="";more=false;clear()}
    fun toggle(pkg:String){selection=if(pkg in selected)selected-pkg else selected+pkg}
    androidx.activity.compose.BackHandler(selecting){clear()}
    if(more)FacetSheet(index,apps.size,filter,query,{next,q->change(next);viewModel.query.value=q},{more=false})
    if(edit.isNotEmpty()) SourceOrderDialog(edit,if(edit.size==1)apps.firstOrNull{it.packageName in edit}?.name.orEmpty() else "${edit.size} apps",
        onClose={edit=emptySet()})
    Column {
        AppsTopBar(viewModel,selecting,{if(selecting)clear() else selecting=true},filter!=Facets() || query.isNotEmpty()){reset()}
        Column(Modifier.fillMaxWidth().padding(horizontal=12.dp)){
            TvTextField(value=query,onValueChange={selection=emptySet();viewModel.query.value=it},
                placeholder={Text("Search apps or packages")},leadingIcon=Icons.Filled.Search,modifier=Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp),verticalAlignment=Alignment.CenterVertically){
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    AppFilterChip(filter==Facets() && query.isEmpty(),"All"){reset()}
                    if(filter.group.isNotEmpty())DismissFilter("By "+filter.group){change(filter.copy(group=""))}
                    filter.picks.forEach { (group,values)->
                        values.filterNot{group=="Tracking" && it in listOf("Tracked","Ignored","Paused")}.forEach {v->
                            DismissFilter(tagName(v)){change(filter.toggle(group,v))}
                        }
                    }
                    for(t in listOf("Tracked","Ignored","Paused")){
                        AppFilterChip(t in filter.picks["Tracking"].orEmpty(),t){change(filter.toggle("Tracking",t))}
                    }
                }
                val n=filter.picks.values.sumOf{it.size}+if(filter.group.isBlank())0 else 1
                TextButton(onClick={more=true}){Text(if(n>0)"Filters · $n" else "Filters")}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("${apps.size} of ${inventory.size}"+if(selecting)" · ${selected.size} selected" else " apps",
                    Modifier.weight(1f).padding(vertical=6.dp),style=MaterialTheme.typography.bodyMedium)
                if(selecting)TextButton(onClick={selection=if(selected==visible)emptySet() else visible}){
                    Text(if(selected==visible)"Deselect all" else "Select all ${visible.size}")
                } else if(updates!=null && seeUpdates!=null && Policies.following.any(Policies::active)){
                    val checking by updates.isChecking.collectAsStateWithLifecycle()
                    TextButton(onClick={if(!checking) updates.refresh();seeUpdates()}){
                        Text(if(checking)"View progress" else "Check tracked apps")
                    }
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
                        sections.forEach{(title,group)->
                            if(title.isNotEmpty())item(key="header:$title"){
                                Row(verticalAlignment=Alignment.CenterVertically){
                                    TextButton(modifier=Modifier.weight(1f),onClick={
                                        collapsed=if(title in collapsed)collapsed-title else collapsed+title
                                    }){Text((if(title in collapsed)"+ " else "− ")+title+" (${group.size})",maxLines=2)}
                                    val ids=group.map{it.packageName}.toSet()
                                    TextButton(onClick={
                                        selecting=true
                                        selection=if(selected.containsAll(ids))selected-ids else selected+ids
                                    }){Text(if(selected.containsAll(ids))"Deselect" else "Select group")}
                                }
                            }
                            if(title !in collapsed)items(group,key={"${title.length}:$title:${it.packageName}"}){app->
                            val tags=index[app.packageName]?.get("Update status").orEmpty()
                            val status=when{
                                "Update available" in tags->"Update ready"
                                "Review required" in tags->"Other release"
                                "Failed check" in tags->"Check incomplete"
                                "Changed rebuild" in tags->"Rebuild"
                                else->""
                            }
                            TvInstalledItem(app,status=status,onIgnore={Policies.track(setOf(it),app.ignored)},
                                onOpenInfo={context.openAppInfo(it)},onFindUpdates=onFindUpdates,
                                selected=if(selecting)app.packageName in selected else null,onSelect={toggle(app.packageName)},onManage={detail=app.packageName})
                            }
                        }
                    }
                }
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
fun AppsTopBar(viewModel: AppsViewModel,selecting:Boolean,toggle:()->Unit,filtered:Boolean,reset:()->Unit) = TopAppBar(
	title = { Text(stringResource(R.string.tab_apps)) },
	colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.statusBarColor()),
	navigationIcon = {
		Box(Modifier.minimumInteractiveComponentSize().size(40.dp), Alignment.Center) {
			Icon(Icons.Filled.Apps, null)
		}
	},
	actions = {
        var local by remember {mutableStateOf(false)}
        if(local)SourceSheet(panel=Panel.LOCAL){local=false}
        if(!selecting)IconButton(onClick={local=true}){Icon(Icons.Default.FileOpen,"Import local APK")}
        if(filtered)IconButton(onClick=reset){Icon(Icons.Default.Close,"Reset search and filters")}
        TextButton(onClick=toggle){Text(if(selecting)"Done" else "Select")}
        if(!selecting)AppsSortAction(viewModel)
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

@Composable private fun DismissFilter(label:String,clear:()->Unit){
    InputChip(selected=true,onClick=clear,label={Text(label,maxLines=1)},trailingIcon={
        Icon(Icons.Default.Close,"Remove $label",Modifier.size(18.dp))
    })
}

@Composable
fun AppsScreenError() = DefaultErrorScreen()
