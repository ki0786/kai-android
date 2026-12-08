package com.kai.assistant.standalone

import com.kai.assistant.standalone.personal.KaiPersonalSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaiPersonalSchemaTest {

    @Test
    fun databaseNameIsPersonalOnly() {
        assertEquals("kai_personal.db", KaiPersonalSchema.DATABASE_NAME)
        assertFalse(KaiPersonalSchema.DATABASE_NAME.contains("books"))
        assertFalse(KaiPersonalSchema.DATABASE_NAME.contains("biz"))
    }

    @Test
    fun requiredTablesPresent() {
        val tables = KaiPersonalSchema.TABLES
        assertTrue(tables.containsAll(
            listOf(
                "evo_skills",
                "evo_preferences",
                "evo_approvals",
                "evo_audit_log",
                "arena_jobs",
            ),
        ))
        assertEquals(5, tables.size)
    }
}
