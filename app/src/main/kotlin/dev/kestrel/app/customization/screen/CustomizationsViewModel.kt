package dev.kestrel.app.customization.screen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.kestrel.app.AppGraph
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** Keeps the Customizations screen's model across a rotation; each change runs at once in the view model's scope. */
internal class CustomizationsViewModel(private val graph: AppGraph) : ViewModel() {
    val model = CustomizationsModel(graph.customizations)

    fun act(block: suspend CustomizationsModel.() -> Unit) {
        viewModelScope.launch(graph.errors, start = CoroutineStart.UNDISPATCHED) { model.block() }
    }
}
