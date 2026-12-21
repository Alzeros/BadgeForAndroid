package com.pengtou.badgelite.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ForbiddenCopyTest {
    private val forbidden = Regex("(wi-?fi|wlan|无线网络|无线局域网|热点)", RegexOption.IGNORE_CASE)
    private val stringLiteral = Regex("\"((?:\\\\.|[^\"\\\\])*)\"")

    @Test
    fun uiStringsAndXmlResourcesContainNoForbiddenTransportWords() {
        val appDir = File(System.getProperty("user.dir") ?: ".")
        val targets = listOf(
            File(appDir, "src/main/res/values"),
            File(appDir, "src/main/java/com/pengtou/badgelite/ui")
        )
        val violations = mutableListOf<String>()
        for (dir in targets) {
            assertTrue("目录不存在: ${dir.absolutePath}", dir.isDirectory)
            dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                if (file.extension == "xml") {
                    if (forbidden.containsMatchIn(text)) {
                        violations.add("${file.name}: matched forbidden word in XML")
                    }
                } else {
                    stringLiteral.findAll(text).forEach { m ->
                        val literal = m.groupValues[1]
                        if (forbidden.containsMatchIn(literal)) {
                            violations.add("${file.name}: \"$literal\"")
                        }
                    }
                }
            }
        }
        assertTrue("发现 UI 禁用词: $violations", violations.isEmpty())
    }
}
