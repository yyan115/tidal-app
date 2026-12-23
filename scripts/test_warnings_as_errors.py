import pathlib
import re
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
# A build file turns the warnings of the Kotlin compiler into errors with this setting. The options of the extension hold for every source set of the
# module: the code, the unit tests and the device tests.
ENABLED = re.compile(r"compilerOptions\s*\{[^}]*\ballWarningsAsErrors\s*(=\s*true\b|\.set\(\s*true\s*\))")
# What turns the warnings off again, or leaves them out of the count.
SWITCHED_OFF = re.compile(
    r"allWarningsAsErrors\s*(=\s*false\b|\.set\(\s*false\s*\))|suppressWarnings|-nowarn|-Xsuppress-warning|-Xwarning-level|-Xno-warn",
    re.IGNORECASE,
)
SCRIPT_SETTING = "org.gradle.kotlin.dsl.allWarningsAsErrors=true"
# The checker of Kotlin that warns of a result that nobody uses. In its full mode it covers every function of the project. In the mode that it has
# without the option it covers the functions of Kotlin itself.
RESULTS = re.compile(r"compilerOptions\s*\{[^}]*\bfreeCompilerArgs\.add\(\s*\"-Xreturn-value-checker=full\"\s*\)")
RESULTS_LEFT_OUT = re.compile(r"-Xreturn-value-checker=(?!full\")|returnValueCheckerMode", re.IGNORECASE)


def modules() -> list[str]:
    """The modules that settings.gradle.kts includes, by folder: ":app" is "app"."""
    text = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
    included = re.search(r"include\(([^)]*)\)", text)
    assert included, "settings.gradle.kts includes no module"
    return re.findall(r'":([^"]+)"', included.group(1))


def fails_on_warnings(build: str) -> bool:
    """Whether the text of a build file turns the warnings of the Kotlin compiler into errors."""
    return ENABLED.search(build) is not None and SWITCHED_OFF.search(build) is None


def fails_on_dropped_results(build: str) -> bool:
    """Whether the text of a build file makes a result that nobody uses an error, for every function of the module."""
    return fails_on_warnings(build) and RESULTS.search(build) is not None and RESULTS_LEFT_OUT.search(build) is None


class WarningsAreErrors(unittest.TestCase):
    """A warning of the Kotlin compiler fails the build in every module, so that a warning is fixed in the change that brings it and the count of them
    stays at zero. A build script is held to the same rule, because Gradle compiles it with the Kotlin compiler."""

    def test_the_modules_are_found(self):
        self.assertEqual({"app", "core", "lint-rules"}, set(modules()))

    def test_every_module_turns_the_warnings_of_the_compiler_into_errors(self):
        for module in modules():
            build = (ROOT / module / "build.gradle.kts").read_text(encoding="utf-8")
            self.assertTrue(fails_on_warnings(build), f"{module}/build.gradle.kts must set allWarningsAsErrors = true in kotlin {{ compilerOptions {{ }} }}")

    def test_the_warnings_of_the_build_scripts_are_errors(self):
        properties = (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines()
        self.assertIn(SCRIPT_SETTING, [line.strip() for line in properties])

    def test_the_check_notices_a_module_that_leaves_the_setting_out(self):
        enabled = "kotlin {\n    jvmToolchain(21)\n    compilerOptions { allWarningsAsErrors = true }\n}\n"
        self.assertTrue(fails_on_warnings(enabled))
        self.assertTrue(fails_on_warnings(enabled.replace("= true", ".set(true)")))
        self.assertFalse(fails_on_warnings("kotlin { jvmToolchain(21) }\n"))
        self.assertFalse(fails_on_warnings(enabled.replace("allWarningsAsErrors = true", "")))
        self.assertFalse(fails_on_warnings(enabled.replace("allWarningsAsErrors = true", "allWarningsAsErrors = false")))
        self.assertFalse(fails_on_warnings(enabled + "tasks.configureEach { suppressWarnings = true }\n"))
        self.assertFalse(fails_on_warnings(enabled + 'freeCompilerArgs.add("-Xsuppress-warning=DEPRECATION")\n'))


class DroppedResultsAreErrors(unittest.TestCase):
    """The answer of a function says whether its work was done. A call that drops it fails the build, unless the call says that it does so on purpose."""

    def test_every_module_fails_on_a_result_that_nobody_uses(self):
        for module in modules():
            build = (ROOT / module / "build.gradle.kts").read_text(encoding="utf-8")
            self.assertTrue(fails_on_dropped_results(build), f'{module}/build.gradle.kts must add "-Xreturn-value-checker=full" to freeCompilerArgs')

    def test_the_check_notices_a_module_that_leaves_the_checker_out(self):
        full = 'kotlin {\n    compilerOptions {\n        allWarningsAsErrors = true\n        freeCompilerArgs.add("-Xreturn-value-checker=full")\n    }\n}\n'
        self.assertTrue(fails_on_dropped_results(full))
        self.assertFalse(fails_on_dropped_results(full.replace("allWarningsAsErrors = true", "")))
        self.assertFalse(fails_on_dropped_results(full.replace("=full", "=check")))
        self.assertFalse(fails_on_dropped_results(full.replace('freeCompilerArgs.add("-Xreturn-value-checker=full")', "")))
        self.assertFalse(fails_on_dropped_results(full + 'tasks.configureEach { args.add("-Xreturn-value-checker=disable") }\n'))
        self.assertFalse(fails_on_dropped_results(full + "kotlin { returnValueCheckerModeForTests = ReturnValueCheckerMode.Disabled }\n"))

    def test_no_annotation_turns_the_checker_off_for_a_piece_of_code(self):
        """A call says it itself with val _ = call(), so that a reader sees each of them."""
        found = [path.relative_to(ROOT).as_posix() for module in modules() for path in sorted((ROOT / module / "src").rglob("*.kt"))
                 if re.search(r'@(?:file:)?Suppress\([^)]*"RETURN_VALUE_NOT_USED', path.read_text(encoding="utf-8"))]
        self.assertEqual([], found)


if __name__ == "__main__":
    unittest.main()
