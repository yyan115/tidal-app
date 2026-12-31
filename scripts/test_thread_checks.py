import json
import pathlib
import re
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
TESTS = ROOT / "app" / "src" / "test" / "kotlin" / "io" / "github" / "yyan115" / "opentune"
APP_BUILD = ROOT / "app" / "build.gradle.kts"
TASK = ":app:threadChecks"


def jobs(workflow: str) -> dict:
    return yaml.safe_load((ROOT / ".github" / "workflows" / workflow).read_text(encoding="utf-8"))["jobs"]


def tasks_of(job: dict) -> set[str]:
    return {word for step in job["steps"] for word in str(step.get("run", "")).split()}


class ThreadChecks(unittest.TestCase):
    """Lincheck changes the classes that are loaded, so the checks of the threads run in a task and a job of their own, and the unit tests leave them out."""

    def test_one_job_of_the_checks_runs_them_and_every_pull_request_needs_it(self):
        checks = jobs("check.yml")
        self.assertEqual(["thread-checks"], [key for key, job in checks.items() if TASK in tasks_of(job)])
        job = checks["thread-checks"]
        self.assertEqual("Thread checks", job["name"])
        # Only a pull request below the top of a stack leaves them out, and the check Full run holds it back until the top has passed them.
        self.assertEqual("${{ !cancelled() && needs.stack.outputs.full_run != 'skip' }}", job["if"])
        for counted in ("budgets", "full-run"):
            self.assertIn("thread-checks", checks[counted]["needs"])
        self.assertIn(job["name"], (ROOT / ".github" / "required-checks.txt").read_text(encoding="utf-8").splitlines())
        budgets = json.loads((ROOT / ".github" / "time-budgets.json").read_text(encoding="utf-8"))
        self.assertLess(budgets["job_minutes"][job["name"]], job["timeout-minutes"])

    def test_the_unit_tests_leave_out_what_the_task_runs(self):
        build = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('val threadChecksPattern = "io.github.yyan115.opentune.threads.*"', build)
        self.assertIn("test.filter.excludeTestsMatching(threadChecksPattern)", build)
        task = build[build.index('tasks.register<Test>("threadChecks")'):]
        task = task[:task.index("\n}\n")]
        self.assertIn("filter.includeTestsMatching(threadChecksPattern)", task)
        # A process of its own for each class, so that the changes of the classes reach no other check.
        self.assertIn("setForkEvery(1)", task)

    def test_every_test_that_uses_lincheck_is_in_the_package_of_the_checks(self):
        used = {path for folder in ("app", "core", "lint-rules") for path in (ROOT / folder / "src").rglob("*.kt")
                if re.search(r"^import org\.jetbrains\.lincheck\b", path.read_text(encoding="utf-8"), re.M)}
        self.assertTrue(used)
        self.assertEqual({TESTS / "threads"}, {path.parent for path in used})


class SharedWalks(unittest.TestCase):
    """Gradle hands the test classes to its processes in turn, in the order of their names. Two classes share each long walk and the random orders of a damaged library, and their names follow each other in that
    order, so each process gets one of them. Before, one process had all four walks and ran for 120 seconds while the other one had ended after 77."""

    def test_the_classes_of_a_walk_follow_each_other_and_are_as_many_as_the_processes(self):
        shares = int(re.search(r"const val SHARES = (\d+)", (TESTS / "Shares.kt").read_text(encoding="utf-8")).group(1))
        build = APP_BUILD.read_text(encoding="utf-8")
        processes = [int(number) for number in re.findall(r"maxParallelForks = (\d+)", build[build.index("unitTests.all"):])]
        # The first number is the one of the picture tests, whose screens are shared by three classes.
        self.assertEqual([3, shares], processes)
        classes, walks = [], {}
        for path in TESTS.glob("*.kt"):
            text = path.read_text(encoding="utf-8")
            classes += re.findall(r"^class (\w+Test)\b", text, re.M)
            for name, walk in re.findall(r"^class (\w+Test) : (\w+)\(\d\)", text, re.M):
                walks.setdefault(walk, []).append(name)
        self.assertEqual({"PlayerWalk", "OutputWalk", "ConnectionWalk", "PlayerRandomRuns", "DamagedLibraryFaults", "HealthyLibraryOrders"}, set(walks))
        ordered = sorted(classes)
        for walk, names in walks.items():
            first = min(ordered.index(name) for name in names)
            self.assertEqual(sorted(names), ordered[first:first + shares], walk)


class LongRuns(unittest.TestCase):
    """The nightly run gives the random runs new seeds, walks further than the checks of a pull request, and runs the checks of the threads with Android."""

    def step(self, word: str = TASK) -> dict:
        found = [step for step in jobs("nightly.yml")["long-runs"]["steps"] if word in str(step.get("run", ""))]
        self.assertEqual(1, len(found), word)
        return found[0]

    def test_every_walk_goes_further_than_in_the_checks_of_a_pull_request(self):
        for name, variable in (("PlayerWalkTest", "PLAYER_WALK_LENGTH"), ("OutputWalkTest", "OUTPUT_WALK_LENGTH"), ("ConnectionWalkTest", "CONNECTION_WALK_LENGTH")):
            source = (TESTS / f"{name}.kt").read_text(encoding="utf-8")
            self.assertIn(f'"{variable}"', source)
            length = int(re.search(r"const val LENGTH = (\d+)", source).group(1))
            # Two classes share each walk, and their names begin with the name of the walk.
            self.assertGreater(int(self.step(f"--tests '*.{name.removesuffix('Test')}*'")["env"][variable]), length, name)

    def test_the_parts_of_the_walk_of_the_player_are_all_of_it(self):
        run = self.step("--tests '*.PlayerWalk*'")["run"]
        parts = re.search(r"for part in ([\d ]+);", run).group(1).split()
        self.assertEqual([str(number) for number in range(1, len(parts) + 1)], parts)
        self.assertIn(f'PLAYER_WALK_PART="$part/{len(parts)}"', run)
        self.assertIn('"PLAYER_WALK_PART"', (TESTS / "PlayerWalkTest.kt").read_text(encoding="utf-8"))

    def test_every_seed_comes_from_the_number_of_the_run_and_a_run_by_hand_can_repeat_it(self):
        step = self.step()
        self.assertEqual("${{ inputs.seed || github.run_id }}", step["env"]["SEED"])
        for variable in ("PLAYER_SEED", "HEALTHY_SEED", "OUTPUT_WALK_SEED", "CONNECTION_WALK_SEED", "LINCHECK_SEED"):
            self.assertRegex(step["run"], rf'\b{variable}="\$(SEED"|\(seq -s, "\$SEED" )')
            self.assertTrue([path for path in TESTS.rglob("*.kt") if f'"{variable}"' in path.read_text(encoding="utf-8")], variable)
        self.assertIn("--tests '*.PlayerRandomRuns*'", step["run"])

    def test_the_checks_that_need_android_run_with_more_scenarios(self):
        self.assertEqual("1", self.step()["env"]["LINCHECK_ANDROID"])
        defaults = [int(number) for path in (TESTS / "threads").glob("*.kt") for number in re.findall(r"const val SCENARIOS = (\d+)", path.read_text(encoding="utf-8"))]
        self.assertGreater(int(self.step()["env"]["LINCHECK_SCENARIOS"]), max(defaults))


if __name__ == "__main__":
    unittest.main()
