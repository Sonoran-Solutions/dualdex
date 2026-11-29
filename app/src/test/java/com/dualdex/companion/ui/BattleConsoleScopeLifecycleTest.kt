package com.dualdex.companion.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleConsoleScopeLifecycleTest {

    @Test
    fun detachedLifecycleNeverAllocatesViewScopeOrLaunchesWork() {
        var allocations = 0
        val controller = AttachedScopeController {
            allocations++
            CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        }

        // Before attach: currentScope stays null and detached guards do not allocate or launch.
        assertNull(controller.currentScope)
        var actionLaunched = false
        controller.currentScope?.launch { actionLaunched = true }
        assertEquals(0, allocations)
        assertFalse(actionLaunched)
        assertNull(controller.currentScope)

        // Attaching allocates exactly one scope and triggers attached callbacks.
        var attachedScopeRef: CoroutineScope? = null
        val attached = controller.onAttach { scope ->
            attachedScopeRef = scope
        }
        assertEquals(1, allocations)
        assertNotNull(controller.currentScope)
        assertTrue(attached.isActive)
        assertTrue(attachedScopeRef === attached)

        // Detaching cancels and clears the scope.
        var cleanupRan = false
        controller.onDetach { cleanupRan = true }
        assertTrue(cleanupRan)
        assertNull(controller.currentScope)
        assertFalse(attached.isActive)

        // Post-detach refresh / click path must not allocate a new scope or launch work.
        controller.currentScope?.launch { actionLaunched = true }
        assertEquals(1, allocations)
        assertFalse(actionLaunched)
        assertNull(controller.currentScope)
    }
}
