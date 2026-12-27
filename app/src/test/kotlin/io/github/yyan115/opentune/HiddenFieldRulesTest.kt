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
 *
 * A field for a secret never shows a letter of it: not on the screen, not to a screen reader and
 * not in the saved state of the screen, which the system keeps in a file.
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

    /**
     * What shows dots in a field of the kind that takes its text as a value. A transformation of
     * our own could show anything, and a password that is visible is not hidden.
     */
    private val dotsForAValue = Regex(
        """\b(?:PasswordVisualTransformation|PasswordTransformationMethod|""" +
            """TYPE_(?!\w*VISIBLE)\w*PASSWORD)\b"""
    )
    private val secureField = Regex("""^\w*SecureTextField\(""")
    private val stateOfSecureField = Regex("""^\w*SecureTextField\((?:state=)?(\w+)[,)]""")

    /** The only mode that shows no letter. The default shows the last one for a moment. */
    private val everyLetterHidden =
        Regex("""[(,]textObfuscationMode=TextObfuscationMode\.Hidden[,)]""")

    /** A secret that is kept where the system saves it. */
    private val savedSecret = Regex(
        """\b(?:val|var)\s+\w*(?:token|password|passphrase|secret)\w*\s*(?:by|=)\s*""" +
            """(?:rememberSaveable|rememberTextFieldState)\b""",
        RegexOption.IGNORE_CASE
    )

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

    /**
     * Whether a secure field hides every letter, tells a screen reader as many dots as it has
     * letters, and keeps its text in memory only. A secure field does none of this by itself.
     */
    private fun hidesEveryLetter(field: SourceText.Found, code: String): Boolean {
        val state = stateOfSecureField.find(field.squeezed)?.groupValues?.get(1) ?: return false
        val dots = """editableText=AnnotatedString("•".repeat($state.text.length))"""
        return everyLetterHidden.containsMatchIn(field.squeezed) && dots in field.squeezed &&
            isKeptInMemory(state, code)
    }

    /** Whether every declaration of [name] in [code] is a text state that is only remembered. */
    private fun isKeptInMemory(name: String, code: String): Boolean {
        val inMemory = Regex(
            """va[lr]\s+$name\s*=\s*remember\s*(?:\([^)]*\))?\s*\{\s*TextFieldState\("""
        )
        val declarations = Regex("""\bva[lr]\s+$name\b""").findAll(code).toList()
        return declarations.isNotEmpty() &&
            declarations.all { inMemory.matchesAt(code, it.range.first) }
    }

    /** Whether a letter of the secret in this field can be read. */
    private fun showsItsSecret(field: SourceText.Found, code: String): Boolean = when {
        // Every secure field is for a secret, whatever its text is called.
        secureField.containsMatchIn(field.squeezed) -> !hidesEveryLetter(field, code)

        !secret.containsMatchIn(field.text) -> false

        else -> !dotsForAValue.containsMatchIn(field.text) ||
            "VisualTransformation.None" in field.text
    }

    /** The lines of [text] where a secret can be read by somebody who should not. */
    private fun shownSecrets(text: String): List<Int> {
        val code = SourceText.code(text)
        val shown = fields(code).filter { showsItsSecret(it, code) }.map { it.line }
        return shown + savedSecret.findAll(code).map { SourceText.lineAt(code, it.range.first) }
    }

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
            "These places let a secret be read: on the screen, by a screen reader or from the " +
                "saved state. A secure field needs TextObfuscationMode.Hidden, dots as its " +
                "editableText and a TextFieldState in remember",
            emptyList<String>(),
            places(::shownSecrets)
        )
    }

    /** The one field for a secret of today, so that the rule is known to read the fields. */
    @Test fun theFieldForTheScrobblingTokenIsFound() {
        val found = sources.flatMap { file ->
            fields(SourceText.code(file.readText())).filter { secret.containsMatchIn(it.text) }
        }
        assertEquals(listOf("OutlinedSecureTextField("), found.map { it.text.lines().first() })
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

    @Test fun theRuleFindsEveryWayToShowTheLettersOfASecret() {
        val kept = "val field = remember { TextFieldState(saved) }"
        val hidden = "textObfuscationMode = TextObfuscationMode.Hidden"
        val told = "Modifier.semantics { editableText = " +
            "AnnotatedString(\"•\".repeat(field.text.length)) }"
        val secure = "$kept\nOutlinedSecureTextField(field, $told, $hidden)"
        val old = "TextField(token, {}, visualTransformation = PasswordVisualTransformation())"
        val right = listOf(secure, secure.replace("(field, ", "(state = field, "), old)
        assertEquals(emptyList<String>(), right.filter { shownSecrets(it).any() })
        val mode = "textObfuscationMode = TextObfuscationMode"
        val wrong = listOf(
            // The default mode shows the last letter.
            secure.replace(", $hidden", ""),
            secure.replace("Outlined", "Basic").replace(", $hidden", ""),
            secure.replace(hidden, "$mode.Visible"),
            secure.replace(hidden, "$mode.RevealLastTyped"),
            secure.replace(hidden, "textObfuscationMode = chosen"),
            secure.replace(hidden, "textObfuscationMode = if (on) $mode else $hidden"),
            // A screen reader hears the letters.
            secure.replace(told, "Modifier"),
            secure.replace("field.text.length", "other.text.length"),
            // The saved state holds the text.
            secure.replace(kept, "val field = rememberTextFieldState(saved)"),
            secure.replace(kept, "val field = rememberSaveable { TextFieldState(saved) }"),
            // Another function of the file keeps a state of the same name in memory.
            kept + "\n" + secure.replace(kept, "val field = rememberTextFieldState(saved)"),
            secure.replace("(field, ", "(rememberTextFieldState(), "),
            "var token by rememberSaveable { mutableStateOf(saved) }",
            // The fields that take their text as a value.
            "TextField(token, {})",
            old.replace("= Password", "= if (show) VisualTransformation.None else Password"),
            old.replace("PasswordVisualTransformation()", "Dots()"),
            "TextField(token, {}, type = InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)"
        )
        assertEquals(emptyList<String>(), wrong.filter { shownSecrets(it).isEmpty() })
    }
}
