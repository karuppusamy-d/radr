package net.techbuz.ridehud.ui

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// A search result on its way into the stop editor.
sealed interface EditorStop {
    data class Finding(val name: String) : EditorStop
    data class Found(val stop: RouteStop) : EditorStop
}

// Lives outside the screen, because turning the phone during a lookup must not lose the stop.
internal class EditorStopLookup(private val scope: CoroutineScope, private val locate: suspend (SearchResult) -> GeoPoint?) {
    private val _stop = MutableStateFlow<EditorStop?>(null)
    val stop: StateFlow<EditorStop?> = _stop.asStateFlow()
    private var job: Job? = null

    fun find(result: SearchResult) {
        job?.cancel()
        _stop.value = EditorStop.Finding(result.title)
        job = scope.launch {
            val point = locate(result)
            ensureActive()
            _stop.value = point?.let { EditorStop.Found(RouteStop(it, result.title)) }
        }
    }

    // The editor has the stop, or was closed and no longer wants it.
    fun clear() {
        job?.cancel()
        _stop.value = null
    }
}
