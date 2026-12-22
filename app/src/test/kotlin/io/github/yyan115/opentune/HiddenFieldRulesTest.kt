package io.github.yyan115.opentune

import io.github.yyan115.opentune.core.SourceText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A field that hides its text on the screen holds a secret, and it tells the keyboard so. A
 * keyboard may learn what is typed into any other field and suggest it later in another app. The
 * keyboard learns nothing from a field of the type Password.
 *
 * Every way of Compose and of Android to hide the text of a field has a name of its own. The rule
 * looks for these names, and not for the fields, so a field that hides its text in an unusual place
 * fails as well.
 */
class HiddenFieldRulesTest {
    private val sources = listOf("main", "debug", "preview").flatMap { set ->
        File("src/$set").walk().filter { it.extension == "kt" }.toList()
    }

    private val hides = Regex(
        """\b(?:\w*VisualTransformation(?!\.None\b)|OutputTransformation|\w*SecureTextField""" +
            """|TextObfuscationMode|PasswordTransformationMethod|TYPE_\w+_PASSWORD)\b"""
    )
    private val passwordKeyboard = Regex(
        """keyboardOptions=KeyboardOptions\((?:[^()]*,)?keyboardType=KeyboardType\.""" +
            """(?:Number)?Password[,)]"""
    )
    private val secret = Regex("token|password|passphrase|secret", RegexOption.IGNORE_CASE)

    private fun fields(code: String) = SourceText.find(code, """\w*TextField""")

    /** The lines of [text] that hide a text without the keyboard for passwords. */
    private fun hiddenWithoutTheKeyboard(text: String): List<Int> {
        // An import of another name would keep the rule from finding the place that uses it.
        val code = SourceText.code(text).lines().joinToString("\n") { line ->
            if (line.startsWith("import ") && " as " !in line) "" else line
        }
        val covered = fields(code).filter { passwordKeyboard.containsMatchIn(it.squeezed) }
            .map { it.line..it.line + it.text.count { char -> char == '\n' } }
        return hides.findAll(code).map { SourceText.lineAt(code, it.range.first) }
            .filter { line -> covered.none { line in it } }.toList()
    }

    /** The lines of [text] with a field for a secret that everybody can read on the screen. */
    private fun shownSecrets(text: String): List<Int> = fields(SourceText.code(text)).filter {
        secret.containsMatchIn(it.text) && !hides.containsMatchIn(it.text)
    }.map { it.line }

    private fun places(find: (String) -> List<Int>) =
        sources.flatMap { file -> find(file.readText()).map { "${file.name}:$it" } }

    @Test fun everyFieldThatHidesItsTextHasTheKeyboardForPasswords() {
        assertTrue("Found ${sources.size} files", sources.size > 100)
        assertEquals(
            "These places hide a text without KeyboardOptions(keyboardType = " +
                "KeyboardType.Password) in the call of the field",
            emptyList<String>(),
            places(::hiddenWithoutTheKeyboard)
        )
    }

    @Test fun everyFieldForASecretHidesItsText() {
        assertEquals(
            "These fields show a secret on the screen",
            emptyList<String>(),
            places(::shownSecrets)
        )
    }

    /** The one field for a secret of today, so that the rule is known to read the fields. */
    @Test fun theFieldForTheScrobblingTokenIsFound() {
        val found = sources.flatMap { file ->
            fields(SourceText.code(file.readText())).filter { secret.containsMatchIn(it.text) }
        }
        assertEquals(listOf("OutlinedTextField("), found.map { it.text.lines().first() })
    }

    @Test fun theRuleFindsEveryWayToHideAText() {
        val password = "keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)"
        val right = listOf(
            "TextField(a, {}, visualTransformation = PasswordVisualTransformation(), $password)",
            "OutlinedTextField(\na,\n{},\n$password,\nvisualTransformation = Dots()\n)",
            "SecureTextField(state, $password)",
            "TextField(a, {}, visualTransformation = PasswordVisualTransformation(), " +
                "keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, " +
                "keyboardType = KeyboardType.NumberPassword))",
            "TextField(a, {}, visualTransformation = VisualTransformation.None)",
            "import androidx.compose.ui.text.input.PasswordVisualTransformation",
            "// PasswordVisualTransformation hides the text"
        )
        assertEquals(emptyList<String>(), right.filter { hiddenWithoutTheKeyboard(it).any() })
        val wrong = listOf(
            "TextField(a, {}, visualTransformation = PasswordVisualTransformation())",
            "TextField(a, {}, visualTransformation = PasswordVisualTransformation(), " +
                "keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))",
            "TextField(a, {}, visualTransformation = PasswordVisualTransformation(), " +
                "keyboardOptions = options)",
            "val dots = PasswordVisualTransformation()\nTextField(a, {}, dots, $password)",
            "class Dots : VisualTransformation",
            "OutlinedSecureTextField(state)",
            "BasicSecureTextField(state, textObfuscationMode = TextObfuscationMode.Hidden)",
            "BasicTextField(state, outputTransformation = OutputTransformation { })",
            "import androidx.compose.ui.text.input.PasswordVisualTransformation as Dots",
            "edit.transformationMethod = PasswordTransformationMethod.getInstance()",
            "edit.inputType = InputType.TYPE_TEXT_VARIATION_PASSWORD"
        )
        assertEquals(emptyList<String>(), wrong.filter { hiddenWithoutTheKeyboard(it).isEmpty() })
        assertEquals(listOf(1), shownSecrets("TextField(token, { token = it })"))
    }
}
