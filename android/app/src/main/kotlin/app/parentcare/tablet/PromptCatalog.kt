package app.parentcare.tablet

import android.content.Context
import java.time.LocalDate

data class Prompt(val id: String, val text: String)

/** Reads one prompt file per language from assets. Missing file falls back to English. */
class PromptCatalog(context: Context, language: String) {
    private val entries: List<Pair<String, String>> =
        load(context, language) ?: load(context, "en") ?: listOf("p1" to "PLACEHOLDER question")

    fun forDate(date: LocalDate): Prompt {
        val index = (date.toEpochDay().mod(entries.size.toLong())).toInt()
        val (baseId, text) = entries[index]
        return Prompt("$date#$baseId", text)
    }

    fun forQuestionId(questionId: String): LocalDate? =
        runCatching { LocalDate.parse(questionId.substringBefore('#')) }.getOrNull()

    private fun load(context: Context, language: String): List<Pair<String, String>>? = runCatching {
        context.assets.open("prompts/$language/prompts.tsv").bufferedReader().useLines { lines ->
            lines.mapNotNull { line ->
                if (line.isBlank() || line.startsWith("#")) return@mapNotNull null
                val tab = line.indexOf('\t')
                if (tab <= 0) null else line.substring(0, tab) to line.substring(tab + 1)
            }.toList()
        }.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
