package com.cruxcoach.android.communityclient

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.ExternalResource

/**
 * Dispatchers.Main for tests of view models that build their states partly on real threads
 * ([com.cruxcoach.communityclient.offMainThread], Dispatchers.Default): [main] from before the test
 * until every view model the test [made] has ended ([end]). Ending cancels the view model's scope
 * and runs [main] until each coroutine in that scope is done, also one that was still busy on a
 * real thread.
 *
 * Only cancelled, such a coroutine could finish after the test had reset Main: it then resumed its
 * collector on the JVM's Main, which does not exist, and the IllegalStateException failed whichever
 * test ran next (as a CompletionHandlerException or an UncaughtExceptionsBeforeTest).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelMainRule(private val main: TestDispatcher) : ExternalResource() {
    private val made = mutableListOf<ViewModel>()

    /** [vm], ended with the test. */
    fun <T : ViewModel> made(vm: T): T = vm.also { made += it }

    /**
     * Ends the view models made so far: a test's last step, so that what goes wrong on the way fails
     * this test. What a failed test left is ended after it, before Main goes back.
     */
    fun end() {
        for (vm in made) {
            val scope = vm.viewModelScope.coroutineContext.job
            scope.cancel()
            val until = System.nanoTime() + 5_000_000_000L
            while (true) {
                main.scheduler.runCurrent()
                if (scope.isCompleted) break
                check(System.nanoTime() < until) { "the view model's coroutines did not end in 5 s: ${scope.children.toList()}" }
                Thread.sleep(1)
            }
        }
    }

    override fun before() = Dispatchers.setMain(main)

    override fun after() {
        try {
            end()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
