package com.apkupdater.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.apkupdater.data.ui.AppsUiState
import com.apkupdater.prefs.Prefs
import com.apkupdater.repository.AppsRepository
import com.apkupdater.util.Badger
import com.apkupdater.util.launchWithMutex
import com.apkupdater.tracked.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex

class AppsViewModel(
    private val repository:AppsRepository,
    private val prefs:Prefs,
    private val badger:Badger
):ViewModel(){
    private val mutex=Mutex()
    private val state=MutableStateFlow<AppsUiState>(AppsUiState.Loading)
    val query=MutableStateFlow("")
    val filter=MutableStateFlow(AppFilter())
    val sortOrder=MutableStateFlow(prefs.appsSortOrder.get())
    fun onSortOrderChange(order:Int){
        prefs.appsSortOrder.put(order)
        sortOrder.value=order
    }
    fun state():StateFlow<AppsUiState> = state
    fun matching()=repository.releases.cache()?.items.orEmpty()
        .filter {it.stage!="empty" && it.issue.isEmpty()}.map {it.pkg}.toSet()

    fun refresh(load:Boolean=true)=viewModelScope.launchWithMutex(mutex,Dispatchers.IO){
        if(load)state.value=AppsUiState.Loading
        repository.getApps().collect { result->
            result.onSuccess {
                state.value=AppsUiState.Success(it)
                badger.changeAppsBadge(it.size.toString())
            }.onFailure {
                state.value=AppsUiState.Error
                badger.changeAppsBadge("!")
                Log.e("InstalledViewModel","Error getting apps.",it)
            }
        }
    }
}
