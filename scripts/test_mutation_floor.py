import pathlib
import re
import unittest

import yaml

import check_limits

ROOT = pathlib.Path(__file__).resolve().parent.parent
BUILD = "core/build.gradle.kts"
# The options that decide which code is changed, which tests run and which changes count. A class or a method that is left out raises the score without
# a test, so the floor of the score holds only while these stay as they are. A test that is left out can only lower the score.
SCOPE = {
    "--targetClasses": "io.github.yyan115.opentune.core.*",
    "--targetTests": "io.github.yyan115.opentune.core.*",
    "--excludedTestClasses": "*.core.Broken*,*.core.faults.*",
    "--excludedMethods": "hashCode,equals,toString,copy,component*",
    "--avoidCallsTo": "kotlin.jvm.internal,kotlin.ranges,kotlin.collections",
    # The settings of the processes that run the tests, which CLOSED and QUICK hold.
    "--jvmArgs": "$closed,$quick",
}
# The processes get the settings that keep the tests off the network and no other one, because a setting can change what a test does.
CLOSED = ('val closed = tasks.test.get().systemProperties.filterKeys { "roxy" in it || "hosts" in it }\n'
          '        .map { "-D${it.key}=${it.value}" }.joinToString(",")\n')
# The flags that change how fast Java runs the tests and not what they do. No other flag may join them.
QUICK = 'val quick = "-XX:+UseSerialGC,-XX:TieredStopAtLevel=1,-XX:ReservedCodeCacheSize=256m"\n'
# The options that have no part in the score.
OTHERS = {"--classPath", "--mutableCodePaths", "--sourceDirs", "--reportDir", "--mutationThreshold", "--threads", "--outputFormats", "--timestampedReports"}


class MutationFloor(unittest.TestCase):
    """PIT changes the code of the core module in small ways, and the share of changes that the tests notice may not fall under the floor."""

    def test_every_class_of_the_module_is_changed_and_no_other_option_narrows_the_score(self):
        build = check_limits.without_comments(BUILD, (ROOT / BUILD).read_text(encoding="utf-8"))
        task = build[build.index('tasks.register<JavaExec>("pitest")'):]
        options = dict(re.findall(r'"(--\w+)" to\s+("[^"]*"|[^\s,]+)', task))
        self.assertIn(CLOSED, task)
        self.assertIn(QUICK, task)
        self.assertEqual(SCOPE, {name: value.strip('"') for name, value in options.items() if name not in OTHERS})
        self.assertEqual(OTHERS, set(options) - set(SCOPE))
        self.assertEqual(len(options), len(re.findall(r'"--\w+', task)), "An option is written in a way that this test does not read")

    def test_the_job_runs_the_task_and_nothing_goes_on_after_a_failure(self):
        steps = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["mutation"]["steps"]
        self.assertEqual(["scripts/gradle_with_retry.sh --no-daemon :core:pitest"], [step["run"].strip() for step in steps if ":core:pitest" in step.get("run", "")])

    def test_the_job_takes_the_compiled_code_and_the_build_scripts_of_main(self):
        steps = yaml.safe_load((ROOT / ".github" / "workflows" / "check.yml").read_text(encoding="utf-8"))["jobs"]["mutation"]["steps"]
        used = [step.get("uses") for step in steps]
        self.assertLess(used.index("./.github/actions/build-results-cache"), len(used) - 1)
        # Gradle runs the task itself each time, since a task of this kind keeps no result for another build.
        self.assertIn('tasks.register<JavaExec>("pitest")', (ROOT / BUILD).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
