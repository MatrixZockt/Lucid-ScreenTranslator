package com.grafizum.lucid

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A pack is keyed by the English the app already says, so two things have to stay
 * true or a language would be translated twice, or asked for a line it does not
 * have. Both are silent on the phone — the app simply stays English — which is
 * what these tests exist for.
 */
class UiTextLineTest {

    /** android/app, read from the path the test task already passes. */
    private val app: File = File(
        requireNotNull(System.getProperty("lucid.appBuildFile")) {
            "lucid.appBuildFile is not set — the test task in app/build.gradle.kts passes it"
        },
    ).parentFile!!

    @Test
    fun `every line the pages are written in is unique`() {
        assertTrue(
            "a line appears twice in UiText.lines, so one of its translations would be lost",
            UiText.linesAreUnique(),
        )
    }

    /**
     * Every sentence the code asks [UiText.line] for has to be in the list, or the
     * page reads in English with no sign that anything is missing.
     */
    @Test
    fun `no sentence is asked for that the pack does not carry`() {
        val pattern = Regex("""UiText\.line\(\s*(?:this|context|activity)\s*,\s*"([^"]+)"""")
        val missing = ArrayList<String>()
        File(app, "src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                for (match in pattern.findAll(file.readText())) {
                    val line = unescape(match.groupValues[1])
                    if (!UiText.carries(line)) missing.add("${file.name}: $line")
                }
            }
        assertTrue("lines asked for that UiText.lines does not have: $missing", missing.isEmpty())
    }

    /**
     * The source text of a literal, with its Kotlin escapes read the way the
     * compiler reads them — a sentence written across two lines with `\n` is the
     * one newline the pack carries, not a backslash and an n.
     */
    private fun unescape(literal: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < literal.length) {
            val char = literal[index]
            if (char != '\\' || index + 1 >= literal.length) {
                out.append(char)
                index++
                continue
            }
            when (val escape = literal[index + 1]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                'u' -> {
                    out.append(literal.substring(index + 2, index + 6).toInt(16).toChar())
                    index += 4
                }
                else -> out.append(escape)
            }
            index += 2
        }
        return out.toString()
    }
}
