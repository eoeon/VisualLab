package com.example.visuallab.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.visuallab.data.DraftRepository
import kotlinx.coroutines.flow.*

data class WorkUiState(
    val goal: Int = 0,
    val candidate: Int = 0,
    val frame: Int = 0,
    val storage: String = "보관함 확인 중"
)

class WorkViewModel(repository: DraftRepository) : ViewModel() {
    private val selection = MutableStateFlow(WorkUiState())
    private val storage = repository.savedCount
        .map { "저장한 작업 · ${it}건" }
        .catch { emit("보관함 읽기 오류") }

    val state = combine(selection, storage) { ui, label -> ui.copy(storage = label) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), WorkUiState())

    fun goal(index: Int) = selection.update { it.copy(goal = index) }
    fun candidate(index: Int) = selection.update { it.copy(candidate = index) }
    fun frame(index: Int) = selection.update { it.copy(frame = index) }

    companion object {
        fun factory(repository: DraftRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { WorkViewModel(repository) } }
    }
}
