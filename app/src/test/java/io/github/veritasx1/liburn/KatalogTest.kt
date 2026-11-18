package io.github.veritasx1.liburn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Every tr("…") text has its English and French line (German is the source). */
class KatalogTest {
    @Test
    fun `jeder Text ist uebersetzt`() {
        val quellen = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
        val texte = quellen.flatMap { f ->
            f.readLines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") || it.trimStart().startsWith("/**") }
                .flatMap { z -> Regex("""tr\("((?:[^"\\]|\\.)*)"""").findAll(z).map { it.groupValues[1] }.toList() }
        }.toSet()
        for (sprache in listOf("en", "fr")) {
            val k = JSONObject(File("src/main/assets/locale/$sprache.json").readText())
            assertEquals("fehlt in $sprache", emptyList<String>(), texte.filterNot { k.has(it) }.sorted())
        }
    }
}
