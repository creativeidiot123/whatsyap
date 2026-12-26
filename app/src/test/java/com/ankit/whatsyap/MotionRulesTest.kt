package com.ankit.whatsyap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Keeps the app on Material 3 Expressive motion. Compose's own defaults and hand-made timings look different next to it. */
class MotionRulesTest {
    private val sources = File("src/main/java/com/ankit/whatsyap").listFiles { file -> file.extension == "kt" }.orEmpty()

    private class Call(val place: String, val line: String, val arguments: List<String>)

    /** Every call of a function whose name fits [name]. */
    private fun calls(name: String) = sources.flatMap { file ->
        val text = file.readText()
        Regex("""(?<![\w])(?<!fun )$name(<[^>(]*>)?\(""").findAll(text).map { call ->
            var depth = 0
            val arguments = mutableListOf(StringBuilder())
            for (at in call.range.last until text.length) {
                val c = text[at]
                if (c == ',' && depth == 1) arguments += StringBuilder() else arguments.last().append(c)
                if (c in "({[") depth++ else if (c in ")}]") depth--
                if (depth == 0) break
            }
            Call("${file.name}:${text.take(call.range.first).count { it == '\n' } + 1}", text.lineSequence().elementAt(text.take(call.range.first).count { it == '\n' }),
                arguments.map { it.toString().removePrefix("(").removeSuffix(")").trim() }.filter { it.isNotEmpty() })
        }
    }

    private fun assertNone(found: List<Call>) = assertEquals(emptyList<String>(), found.map { it.place })

    @Test fun animationsUseTheThemesSprings() {
        assertTrue(sources.size > 50)
        // Page fades follow the finger. Elsewhere only what runs as long as something lasts has a time of its own.
        assertNone(calls("(tween|spring|keyframes)").filter {
            it.place.substringBefore(':') !in setOf("PageMotion.kt", "TabSwitch.kt", "AppNav.kt") &&
                "infiniteRepeatable" !in it.line && "LinearEasing" !in it.line
        })
        assertNone(calls("(animateItem|animateContentSize|fadeIn|fadeOut|scaleIn|scaleOut|slideIn\\w*|slideOut\\w*|expand(In|Horizontally|Vertically)|shrink(Out|Horizontally|Vertically))")
            .filter { it.arguments.isEmpty() })
        val states = calls("animate\\w+AsState")
        assertTrue(states.size > 5)
        assertNone(states.filter { it.arguments.size < 2 || it.arguments[1].startsWith("label") })
        val shown = calls("AnimatedVisibility")
        assertTrue(shown.size > 5)
        assertNone(shown.filter { call -> call.arguments.none { it.startsWith("enter") } || call.arguments.none { it.startsWith("exit") } })
    }

    @Test fun buttonsChangeShapeWhenPressed() {
        val buttons = calls("(Text|Outlined|FilledTonal|Icon|FilledIcon|FilledTonalIcon|OutlinedIcon)?Button")
        assertTrue(buttons.size > 100)
        assertNone(buttons.filter { call -> call.arguments.none { it.startsWith("shapes = ") } })
    }
}
