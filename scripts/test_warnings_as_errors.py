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


def modules() -> list[str]:
    """The modules that settings.gradle.kts includes, by folder: ":app" is "app"."""
    text = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
    included = re.search(r"include\(([^)]*)\)", text)
    assert included, "settings.gradle.kts includes no module"
    return re.findall(r'":([^"]+)"', included.group(1))


def fails_on_warnings(build: str) -> bool:
    """Whether the text of a build file turns the warnings of the Kotlin compiler into errors."""
    return ENABLED.search(build) is not None and SWITCHED_OFF.search(build) is None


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


if __name__ == "__main__":
    unittest.main()
