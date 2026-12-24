package com.cruxcoach.android.ui.board

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ends view models that work on the real IO dispatcher. Call it before `Dispatchers.resetMain()`: work that
 * comes back to Main later throws where nobody catches it, and fails whichever test runs next.
 */
internal fun endViewModels(models: Collection<ViewModel>) {
    runBlocking {
        withTimeoutOrNull(5_000) { models.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
    }
}
