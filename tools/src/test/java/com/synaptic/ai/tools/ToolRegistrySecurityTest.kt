package com.synaptic.ai.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistrySecurityTest {
    @Test
    fun freeFormShellToolIsNotRegistered() {
        assertNull(ToolRegistry.get("shell"))
    }

    @Test
    fun forceStopRequiresPackageAndExplicitConfirmation() {
        val definition = ToolRegistry.get("force_stop_app")
        assertNotNull(definition)
        assertTrue(definition!!.requiresConfirmation)
        assertEquals(ToolRegistry.Permission.SHIZUKU, definition.permission)
        assertTrue(ToolRegistry.validate("force_stop_app", "{}")!!.contains("packageName"))
    }

    @Test
    fun logcatRequiresExplicitScopeAndConfirmation() {
        val definition = ToolRegistry.get("logcat_snapshot")
        assertNotNull(definition)
        assertTrue(definition!!.requiresConfirmation)
        assertTrue(ToolRegistry.validate("logcat_snapshot", "{}")!!.contains("scope"))
    }

    @Test
    fun processSnapshotIsRegisteredAsShizukuTool() {
        val definition = ToolRegistry.get("process_monitor_snapshot")
        assertNotNull(definition)
        assertEquals(ToolRegistry.Permission.SHIZUKU, definition!!.permission)
        assertNull(ToolRegistry.validate("process_monitor_snapshot", "{}"))
    }
}
