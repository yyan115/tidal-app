import json
import pathlib
import re
import subprocess
import sys
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import check_limits  # noqa: E402

CONFIGS = ROOT / "config" / "detekt"
# The only rules that may run, by rule set. Each measures the size or the tangle of a function, a class or a file, and the formatter and
# Android Lint cover everything else.
ALLOWED = {
    "complexity": {"CognitiveComplexMethod", "CyclomaticComplexMethod", "ComplexCondition", "ComplexInterface", "LargeClass", "LongMethod",
                   "LongParameterList", "NestedBlockDepth", "TooManyFunctions"},
    "style": {"ReturnCount", "ThrowsCount"},
}
# The rule sets of detekt that are listed in the configuration as off.
OFF = {"comments", "coroutines", "empty-blocks", "exceptions", "naming", "performance", "potential-bugs"}
# The functions that the run of the composable functions takes over from the run of the other code.
COMPOSABLE_RULES = {"CognitiveComplexMethod", "CyclomaticComplexMethod", "LongMethod", "LongParameterList"}
NUMBERS = re.compile(r"threshold|thresholdIn\w+|functionThreshold|constructorThreshold|max", re.IGNORECASE)
SETTINGS_OF_THE_BUILD = {"build", "config", "processors", "console-reports", "output-reports"}


def configuration(name: str) -> dict:
    return yaml.safe_load((CONFIGS / name).read_text(encoding="utf-8"))


def rules(name: str):
    """The rule sets of a configuration and their rules, as set, rule and settings."""
    for group, content in configuration(name).items():
        if group in SETTINGS_OF_THE_BUILD:
            continue
        for rule, settings in content.items():
            if rule != "active":
                yield group, rule, settings


def thresholds(settings: dict) -> dict:
    return {key: value for key, value in settings.items() if NUMBERS.fullmatch(key) and isinstance(value, int)}


class DetektLimits(unittest.TestCase):
    """The size and the tangle of the code are limited with detekt. A function or a class that grows past a threshold fails the build, and the
    thresholds only go down."""

    def test_there_is_one_configuration_for_each_run(self):
        self.assertEqual(["composables.yml", "main.yml", "tests.yml"], sorted(path.name for path in CONFIGS.iterdir()))

    def test_the_build_job_runs_the_three_checks(self):
        workflow = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))
        commands = [str(step.get("run", "")) for step in workflow["jobs"]["build"]["steps"] if "gradle_with_retry.sh" in str(step.get("run", ""))]
        self.assertEqual(1, len(commands), "The job Build and lint has one call of Gradle")
        self.assertTrue({"detekt", "detektComposables", "detektTest"} <= set(commands[0].split()))

    def test_only_rules_of_size_and_tangle_are_on(self):
        for name in sorted(path.name for path in CONFIGS.iterdir()):
            for group, content in configuration(name).items():
                if group in SETTINGS_OF_THE_BUILD:
                    continue
                if group in ALLOWED:
                    self.assertIs(True, content["active"], f"{name}: {group}")
                else:
                    self.assertIn(group, OFF, f"{name}: the rule set {group} is not one that is listed as off")
                    self.assertEqual({"active": False}, content, f"{name}: {group} must be off and hold no rule")
            expected = OFF | ({"complexity"} if name == "composables.yml" else set(ALLOWED))
            self.assertEqual(expected, {group for group in configuration(name) if group not in SETTINGS_OF_THE_BUILD}, name)
            for group, rule, settings in rules(name):
                if group in ALLOWED:
                    self.assertIn(rule, ALLOWED[group], f"{name}: {group}/{rule} is not a rule of size or tangle")
                    self.assertIs(True, settings["active"], f"{name}: {group}/{rule}")

    def test_the_configuration_is_built_from_nothing_and_fails_on_a_finding_or_a_mistake(self):
        for name in sorted(path.name for path in CONFIGS.iterdir()):
            settings = configuration(name)
            self.assertEqual(0, settings["build"]["maxIssues"], name)
            self.assertIs(True, settings["config"]["validation"], name)
            self.assertIs(True, settings["config"]["warningsAsErrors"], name)
        build = "\n".join(line for line in (ROOT / "build.gradle.kts").read_text(encoding="utf-8").splitlines() if not line.lstrip().startswith("//"))
        self.assertIn("buildUponDefaultConfig = false", build)
        for forbidden in ("allRules", "baseline", "disableDefaultRuleSets", "ignoreFailures", "autoCorrect"):
            self.assertNotIn(forbidden, build)

    def test_there_is_no_baseline_and_no_suppression(self):
        files = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.split("\n")
        self.assertEqual([], [path for path in files if "baseline" in path.lower() and path.endswith(".xml")])
        names = "|".join(sorted(rule for group in ALLOWED.values() for rule in group))
        suppression = re.compile(rf"@Suppress\([^)]*\b(?:{names}|detekt\.\w+|all)\b|//\s*detekt|@file:Suppress\([^)]*(?:{names})")
        found = [path for path in files if path.endswith(".kt") and suppression.search((ROOT / path).read_text(encoding="utf-8"))]
        self.assertEqual([], found, "A threshold is the record, so no code is excluded from a rule")

    def test_the_composable_functions_have_limits_of_their_own_that_the_other_code_does_not_share(self):
        main = {rule: settings for _, rule, settings in rules("main.yml")}
        composables = {rule: settings for _, rule, settings in rules("composables.yml")}
        self.assertEqual(COMPOSABLE_RULES, set(composables))
        for rule, settings in main.items():
            ignored = settings.get("ignoreAnnotated")
            self.assertEqual(["Composable"] if rule in COMPOSABLE_RULES else None, ignored, f"main.yml: {rule}")
        for rule, settings in composables.items():
            self.assertNotIn("ignoreAnnotated", settings, f"composables.yml: {rule}")
            for key, value in thresholds(settings).items():
                self.assertGreaterEqual(value, thresholds(main[rule])[key], f"composables.yml: {rule} {key} is tighter than the limit of the other code")
        for _, rule, settings in rules("tests.yml"):
            self.assertNotIn("ignoreAnnotated", settings, f"tests.yml: {rule}")

    def test_every_threshold_is_in_the_registry_and_may_only_go_down(self):
        registry = {(entry["file"], entry["pattern"]): entry
                    for entry in json.loads((ROOT / ".github" / "limits.json").read_text(encoding="utf-8"))["limits"]
                    if entry["file"].startswith("config/detekt/")}
        for name in sorted(path.name for path in CONFIGS.iterdir()):
            file = f"config/detekt/{name}"
            text = (CONFIGS / name).read_text(encoding="utf-8")
            expected = sorted(value for _, _, settings in rules(name) for value in thresholds(settings).values())
            listed = []
            for (path, _), entry in registry.items():
                if path != file:
                    continue
                self.assertEqual("down", entry["direction"], entry["name"])
                found = check_limits.values(entry, text)
                self.assertEqual(1, len(found), entry["name"])
                listed.append(int(found[()]))
            self.assertEqual(expected, sorted(listed), f"{file}: every threshold needs one entry in .github/limits.json, and no entry can be left over")


if __name__ == "__main__":
    unittest.main()
