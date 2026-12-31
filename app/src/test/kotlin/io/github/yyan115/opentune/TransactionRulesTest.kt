package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A transaction that is ended by hand in a finally block hides the error of its write when SQLite
 * has ended it already, as it does when the storage is full. So the app starts every transaction
 * through inTransaction of Transactions.kt.
 */
class TransactionRulesTest {
    private val byHand = Regex("""\bbeginTransaction\w*\(|\.transaction\s*[({]""")

    // Fixes the kind (rule): Downloads marked as failed when the library has no room left
    @Test fun everyTransactionOfTheAppStartsInOnePlace() {
        val found = File("src/main/kotlin").walk()
            .filter { it.extension == "kt" && it.name != "Transactions.kt" }
            .flatMap { file ->
                val code = SourceText.code(file.readText())
                byHand.findAll(code).map {
                    "${file.name}:${SourceText.lineAt(code, it.range.first)}"
                }
            }
            .toList()
        assertEquals(emptyList<String>(), found)
    }
}
