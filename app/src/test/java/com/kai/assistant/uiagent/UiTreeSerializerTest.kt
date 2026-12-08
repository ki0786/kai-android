package com.kai.assistant.uiagent

import com.kai.assistant.uiagent.service.UiTreeSerializer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeSerializerTest {
    @Test
    fun redactsPasswordAndUpiFields() {
        val root = UiNodeSnapshot(
            id = "n0",
            className = "android.widget.FrameLayout",
            children = listOf(
                UiNodeSnapshot(
                    id = "n1",
                    className = "android.widget.EditText",
                    text = "secret-pin-9999",
                    password = true,
                    editable = true,
                ),
                UiNodeSnapshot(
                    id = "n2",
                    className = "android.widget.TextView",
                    text = "Enter UPI PIN",
                    clickable = true,
                ),
                UiNodeSnapshot(
                    id = "n3",
                    className = "android.widget.TextView",
                    text = "123456",
                    contentDescription = "otp",
                ),
                UiNodeSnapshot(
                    id = "n4",
                    className = "android.widget.Button",
                    text = "Continue",
                    clickable = true,
                ),
            ),
        )
        val tree = UiTreeSerializer.serialize(root, appLabel = "Pay", packageName = "com.example.pay")
        assertTrue(tree.redacted >= 1)
        assertTrue(tree.json.contains("[REDACTED_PASSWORD]") || tree.json.contains("[REDACTED_SENSITIVE]"))
        assertFalse(tree.json.contains("secret-pin-9999"))
        assertTrue(tree.json.contains("Continue"))
        assertTrue(tree.nodeCount >= 2)
    }

    @Test
    fun prunesDeepNoisyContainers() {
        fun nest(depth: Int): UiNodeSnapshot {
            if (depth == 0) {
                return UiNodeSnapshot(
                    id = "leaf",
                    className = "android.widget.TextView",
                    text = "Hello",
                )
            }
            return UiNodeSnapshot(
                id = "d$depth",
                className = "android.widget.FrameLayout",
                children = listOf(nest(depth - 1)),
            )
        }
        val tree = UiTreeSerializer.serialize(nest(20))
        assertTrue(tree.pruned > 0)
        assertTrue(tree.nodeCount <= UiTreeSerializer.MAX_NODES)
        assertTrue(tree.contentHash.isNotBlank())
    }

    @Test
    fun emptyRootIsStable() {
        val tree = UiTreeSerializer.serialize(null)
        assertTrue(tree.nodeCount == 0)
        assertTrue(tree.json.contains("\"nodes\":[]"))
    }
}
