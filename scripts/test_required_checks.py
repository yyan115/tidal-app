import itertools
import pathlib
import re
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
REQUIRED = ROOT / ".github" / "required-checks.txt"
NOT_REQUIRED = ROOT / ".github" / "not-required-checks.txt"
COUNTED_BY = "counted by "
# The conditions of a job that runs for every pull request, also after a failure. The second one leaves the job out only on a push to main
# (scripts/test_device_tests_of_main.py), and the third one outside of a pull request.
ALWAYS = ("always()", "${{ always() && !(github.event_name == 'push' && needs.device-decision.outputs.device_tests == 'skip') }}",
          "always() && github.event_name == 'pull_request'")
# Below the top of a stack a job can be left out with its parts. This check is missing there until the full run of the top has passed, so it has to be required.
FULL_RUN = "Full run"
# The one for the pictures is missing where another pull request of the stack compares them, and Full run waits for that comparison as well.
IN_A_STACK = tuple("${{ always() && needs.stack.outputs.%s != 'skip' }}" % output for output in ("full_run", "pictures"))


def lookup(values: dict, path: str):
    """A value of the matrix, such as api or screen.name."""
    value = values
    for part in path.split("."):
        value = value[part]
    return value


def combinations(matrix) -> list[dict] | None:
    """The values of each job of a matrix, or None when they are known only while the workflow runs."""
    keys = [] if isinstance(matrix, str) else [key for key in matrix if key not in ("include", "exclude")]
    if isinstance(matrix, str) or not all(isinstance(values, list) for values in matrix.values()):
        return None
    left_out = [rule.items() for rule in matrix.get("exclude", [])]
    listed = [dict(zip(keys, values)) for values in itertools.product(*(matrix[key] for key in keys))] if keys else []
    listed = [values for values in listed if not any(rule <= values.items() for rule in left_out)]
    # GitHub adds an entry of include to each combination whose values it does not change, and makes a new combination of an entry that fits none.
    originals = [dict(values) for values in listed]
    for extra in matrix.get("include", []):
        fitting = [values for values, original in zip(listed, originals) if all(original.get(key, value) == value for key, value in extra.items())]
        for values in fitting:
            values.update(extra)
        if not fitting:
            listed.append(dict(extra))
    return listed


def written_name(identifier: str, job: dict) -> str:
    """The name of a job as its workflow writes it. The name of a full run has an expression at its end that is empty there, and that of the many runs of new tests has one
    at its beginning."""
    return re.sub(r"^\$\{\{ github\.event_name .*?\}\}|\$\{\{ github\.event_name .*?\}\}$", "", str(job.get("name", identifier)))


def own_names(identifier: str, job: dict) -> list[str]:
    """The names of the jobs that GitHub makes of one job of a workflow. A name whose values are known only in the run stays as the workflow writes it."""
    name = written_name(identifier, job)
    listed = combinations((job.get("strategy") or {}).get("matrix") or {})
    if not listed:
        return [name]
    return [re.sub(r"\$\{\{\s*matrix\.([\w.]+)\s*\}\}", lambda found: str(lookup(values, found.group(1))), name) for values in listed]


def read(workflow: pathlib.Path) -> dict:
    return yaml.safe_load(workflow.read_text(encoding="utf-8")) or {}


def workflows(folder: pathlib.Path) -> list[pathlib.Path]:
    return sorted([*folder.glob("*.yml"), *folder.glob("*.yaml")])


def reported(workflow: pathlib.Path) -> list[dict]:
    """The checks that a workflow reports, each with its name, the name as the workflow writes it, its job and the identifier of the job. A job that
    calls another workflow reports the checks of that workflow, with its own name in front."""
    found = []
    for identifier, job in (read(workflow).get("jobs") or {}).items():
        written, called = written_name(identifier, job), str(job.get("uses", ""))
        for name in own_names(identifier, job):
            if called.startswith("./"):
                for check in reported(workflow.parent / pathlib.Path(called).name):
                    found.append({**check, "name": f"{name} / {check['name']}", "written": f"{written} / {check['written']}"})
            else:
                found.append({"name": name, "written": written, "id": identifier, "job": job, "workflow": workflow.name})
    return found


def job_names(workflow: pathlib.Path) -> set[str]:
    """The names of the checks that a workflow reports, with the matrix of each job written out."""
    return {check["name"] for check in reported(workflow)}


def runs_for_pull_requests(workflow: pathlib.Path) -> bool:
    # YAML reads the key "on" as the value true.
    events = read(workflow)
    events = events.get("on", events.get(True)) or []
    return bool({"pull_request", "pull_request_target"} & ({events} if isinstance(events, str) else set(events)))


def listed_lines(path: pathlib.Path) -> list[str]:
    return [line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")]


def quoted(names: list[str]) -> str:
    """The names in quotation marks, because a name can hold a comma."""
    return ", ".join(f'"{name}"' for name in names)


def counted(entry: str, reason: str, checks: list[dict], required: list[str]) -> str | None:
    """What is wrong with a job whose reason says that another job counts it. A ruleset counts a skipped job as passed, and a job is skipped when a job
    that it needs has failed, so the job that counts the others must always run."""
    counter = reason.removeprefix(COUNTED_BY)
    part = next(check for check in checks if check["written"] == entry)
    counting = [check for check in checks if check["written"] == counter and check["workflow"] == part["workflow"]]
    if not counting:
        return f"'{entry}' is said to be counted by '{counter}', and {part['workflow']} has no such job."
    needs = counting[0]["job"].get("needs") or []
    if part["id"] not in ([needs] if isinstance(needs, str) else needs):
        return f"'{entry}' is said to be counted by '{counter}', which does not need the job {part['id']}."
    condition = counting[0]["job"].get("if")
    if condition not in ALWAYS and not (condition in IN_A_STACK and FULL_RUN in required):
        return f"'{entry}' is said to be counted by '{counter}', which does not run always and passes as skipped when a part fails."
    missing = [check["name"] for check in counting if check["name"] not in required]
    return f"'{entry}' is said to be counted by '{counter}', which is not required: {quoted(missing)}." if missing else None


def problems(folder: pathlib.Path, required: list[str], not_required: list[str]) -> list[str]:
    """What is wrong with the two lists of checks. folder holds the workflows, and the lines are those of the two files."""
    checks = [check for path in workflows(folder) if runs_for_pull_requests(path) for check in reported(path)]
    names, found, exempt = {check["name"] for check in checks}, [], set()
    for line in not_required:
        entry, _, reason = (part.strip() for part in line.partition(" | "))
        covered = {check["name"] for check in checks if check["written"] == entry}
        exempt |= covered
        if not covered:
            found.append(f"No job of a pull request has the name '{entry}'. Remove the line from .github/not-required-checks.txt.")
        elif not reason:
            found.append(f"'{entry}' has no reason in .github/not-required-checks.txt. Write it behind ' | '.")
        elif reason.startswith(COUNTED_BY):
            wrong = counted(entry, reason, checks, required)
            found += [wrong] if wrong else []
    found += [f"'{name}' is in .github/required-checks.txt twice." for name in sorted({name for name in required if required.count(name) > 1})]
    found += [f"'{name}' is in both lists. Remove it from one." for name in sorted(exempt & set(required))]
    gone = [name for name in required if name not in names]
    if gone:
        found.append(f"No job of a pull request reports these required checks, so nothing could be merged: {quoted(gone)}. "
                     "Change the ruleset together with the workflow.")
    missing = sorted(names - exempt - set(required))
    if missing:
        found.append(f"A pull request could be merged although these checks failed: {quoted(missing)}. Add each to .github/required-checks.txt, and "
                     "after the merge to the ruleset \"Protect main\", or add its job to .github/not-required-checks.txt with the reason.")
    return found


class RequiredChecks(unittest.TestCase):
    """The ruleset "Protect main" waits for checks by name. A job that is renamed in a workflow would leave the ruleset waiting for a check that never comes,
    and nothing could be merged. A new job that the ruleset does not name lets a change in although the job failed. The names that the ruleset requires
    are kept in .github/required-checks.txt, the other jobs of a pull request in .github/not-required-checks.txt with their reasons, and this test holds
    both against the workflows. scripts/check_ruleset.py holds the ruleset itself against the first file."""

    def test_every_check_of_a_pull_request_is_required_or_has_a_reason_why_it_is_not(self):
        required, not_required = listed_lines(REQUIRED), listed_lines(NOT_REQUIRED)
        self.assertTrue(required)
        found = problems(WORKFLOWS, required, not_required)
        self.assertEqual([], found, "\n" + "\n".join(found))

    def test_the_device_check_of_a_version_fails_when_a_part_fails(self):
        jobs = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]
        device, result = jobs["device"], jobs["device-result"]
        self.assertEqual("Android ${{ matrix.api }} device tests", result["name"])
        # A ruleset counts a skipped job as passed, and a job is skipped when a job that it needs has failed. So the job must always run, also in a pull request that
        # left the device tests out. The one exception is a push to main, where no ruleset waits for a check. scripts/test_device_tests_of_main.py holds that no
        # other event leaves the job out.
        self.assertEqual("${{ always() && !(github.event_name == 'push' && needs.device-decision.outputs.device_tests == 'skip') }}", result["if"])
        self.assertEqual(["stack", "device", "device-decision"], result["needs"])
        self.assertFalse(result["strategy"]["fail-fast"])
        # Each version of the device tests has its check, and the check counts the parts that the version runs in.
        self.assertEqual(device["strategy"]["matrix"]["api"], result["strategy"]["matrix"]["api"])
        parts = len(device["strategy"]["matrix"]["part"])
        self.assertIn(f"scripts/device_result.sh ${{{{ matrix.api }}}} {parts}", str(result["steps"]))
        self.assertEqual("read", result["permissions"]["actions"])

    def test_a_workflow_that_calls_the_checks_gives_them_every_permission_that_their_jobs_ask_for(self):
        # A called workflow gets no permission that the calling job does not have, and the run does not start when one is missing.
        checks = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))
        asked = dict(checks.get("permissions") or {})
        for job in checks["jobs"].values():
            asked.update(job.get("permissions") or {})
        self.assertEqual({"contents": "read", "actions": "read", "pull-requests": "read"}, asked, "The checks only read")
        callers = []
        for path in WORKFLOWS.glob("*.yml"):
            for name, job in (yaml.safe_load(path.read_text(encoding="utf-8")).get("jobs") or {}).items():
                if str(job.get("uses", "")).endswith("/check.yml"):
                    callers.append(f"{path.name}:{name}")
                    self.assertEqual(asked, job.get("permissions"), f"{path.name}:{name}")
        self.assertEqual(["release.yml:check"], callers)

    def test_every_android_version_of_the_checks_runs_every_part_of_the_device_tests(self):
        device = yaml.safe_load((WORKFLOWS / "check.yml").read_text(encoding="utf-8"))["jobs"]["device"]
        matrix = device["strategy"]["matrix"]
        self.assertEqual([29, 33, 36, "37.0"], matrix["api"])
        self.assertNotIn("exclude", matrix)
        parts = matrix["part"]
        self.assertEqual(list(range(1, len(parts) + 1)), parts)
        # The number of shards that the script is given is the number of parts of the matrix, so that no shard is left out.
        self.assertIn(f"scripts/run_device_tests.sh ${{{{ matrix.api }}}} {len(parts)} ${{{{ matrix.part }}}}", str(device["steps"]))
        self.assertIn(f"part ${{{{ matrix.part }}}} of {len(parts)}", device["name"])

    def test_the_nightly_run_is_not_a_required_check(self):
        required = REQUIRED.read_text(encoding="utf-8")
        self.assertNotIn("Nightly", required)
        self.assertFalse([name for name in job_names(WORKFLOWS / "nightly.yml") if name in required.splitlines()])

    def test_the_nightly_run_covers_every_android_version_and_five_sizes(self):
        nightly = yaml.safe_load((WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        matrix = nightly["jobs"]["device"]["strategy"]["matrix"]
        # Android 10 to Android 16 by their level, and Android 17 by the name of its system image, which carries a minor version.
        self.assertEqual([*range(29, 37), "37.0"], sorted(matrix["api"], key=float))
        self.assertEqual(5, len(matrix["screen"]))
        # Each pair of a version and a size runs its tests in two jobs.
        self.assertEqual([1, 2], matrix["part"])
        names = [name for name in job_names(WORKFLOWS / "nightly.yml") if re.match(r"Android [\d.]+, ", name)]
        self.assertEqual(45, len({name.rsplit(", part ", 1)[0] for name in names}))
        self.assertEqual(90, len(names))

    def test_the_nightly_run_downloads_every_song_of_every_size_of_the_queue(self):
        nightly = yaml.safe_load((WORKFLOWS / "nightly.yml").read_text(encoding="utf-8"))
        run = nightly["jobs"]["large-queues"]["strategy"]["matrix"]["songs"]
        listed = sorted(int(size) for entry in run for size in entry["sizes"].split(","))
        # The sizes of the test itself, without the smallest one, which the checks of a pull request download in full.
        source = (ROOT / "app/src/androidTest/kotlin/io/github/yyan115/opentune/DownloadScaleTest.kt").read_text(encoding="utf-8")
        sizes = [int(size.replace("_", "")) for size in re.search(r"fun sizes\(\) = listOf\(([\d_, ]+)\)", source).group(1).split(",")]
        self.assertEqual(sorted(sizes)[1:], listed)


CHECK = """
on:
  push:
  pull_request:
jobs:
  build:
    name: Build
  part:
    name: Tests, part ${{ matrix.part }}
    strategy:
      matrix:
        part: [1, 2]
  whole:
    name: Tests
    needs: part
    if: always()
"""
NIGHTLY = "on: {schedule: [{cron: '1 2 * * *'}]}\njobs: {long: {name: Long tests}}\n"
PARTS = "Tests, part ${{ matrix.part }} | counted by Tests"


class ListsOfChecks(unittest.TestCase):
    """The rule of the two lists, on workflows that each test writes."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)

    def found(self, check: str = CHECK, required=("Build", "Tests"), not_required=(PARTS,), **others: str) -> list[str]:
        for name, text in {"check": check, "nightly": NIGHTLY, **others}.items():
            (self.folder / f"{name}.yml").write_text(text, encoding="utf-8")
        return problems(self.folder, list(required), list(not_required))

    def names(self, text: str) -> set[str]:
        (self.folder / "names.yml").write_text(text, encoding="utf-8")
        return job_names(self.folder / "names.yml")

    def test_lists_that_name_every_check_of_a_pull_request_are_no_problem(self):
        self.assertEqual([], self.found())

    def test_a_new_job_that_neither_list_names_is_found_with_its_name(self):
        found = self.found(CHECK + "  lint:\n    name: Lint\n  docs:\n    runs-on: ubuntu-24.04\n")
        self.assertEqual(["A pull request could be merged although these checks failed: \"Lint\", \"docs\". Add each to .github/required-checks.txt, and after "
                          "the merge to the ruleset \"Protect main\", or add its job to .github/not-required-checks.txt with the reason."], found)
        self.assertEqual([], self.found(CHECK + "  lint:\n    name: Lint\n", required=("Build", "Tests", "Lint")))
        self.assertEqual([], self.found(CHECK + "  lint:\n    name: Lint\n", not_required=(PARTS, "Lint | it only writes a summary")))

    def test_every_value_of_the_matrix_of_a_new_job_is_named(self):
        for part in ("Tests, part 1", "Tests, part 2"):
            self.assertIn(part, self.found(not_required=())[0])

    def test_a_new_workflow_is_read_in_every_form_of_its_events_and_with_both_endings(self):
        for events in ("pull_request", "[push, pull_request]", "{pull_request: {branches: [main]}}", "pull_request_target"):
            self.assertIn("although these checks failed: \"Extra\".", self.found(extra=f"on: {events}\njobs: {{extra: {{name: Extra}}}}\n")[0], events)
        for events in ("push", "[push, workflow_dispatch]", "{workflow_call: }"):
            self.assertEqual([], self.found(extra=f"on: {events}\njobs: {{extra: {{name: Extra}}}}\n"), events)
        (self.folder / "other.yaml").write_text("on: pull_request\njobs: {other: {name: Other}}\n", encoding="utf-8")
        self.assertIn("although these checks failed: \"Other\".", self.found()[0])

    def test_a_required_check_that_no_pull_request_reports_is_found(self):
        # A name that only a workflow of the night reports never comes on a pull request.
        for name in ("Builds", "Long tests"):
            self.assertIn(f'nothing could be merged: "{name}".', self.found(required=("Build", "Tests", name))[0])

    def test_a_line_without_a_job_or_without_a_reason_is_found(self):
        self.assertEqual(["No job of a pull request has the name 'Lint'. Remove the line from .github/not-required-checks.txt."],
                         self.found(not_required=(PARTS, "Lint | it only writes a summary")))
        self.assertIn("'Tests, part ${{ matrix.part }}' has no reason", self.found(not_required=("Tests, part ${{ matrix.part }}",))[0])

    def test_a_name_in_both_lists_or_twice_in_one_is_found(self):
        self.assertEqual(["'Build' is in both lists. Remove it from one."], self.found(not_required=(PARTS, "Build | it is slow")))
        self.assertEqual(["'Build' is in .github/required-checks.txt twice."], self.found(required=("Build", "Tests", "Build")))

    def test_a_job_that_is_said_to_be_counted_is_counted(self):
        self.assertIn("check.yml has no such job", self.found(not_required=("Tests, part ${{ matrix.part }} | counted by Test",))[0])
        self.assertIn("which does not need the job part", self.found(CHECK.replace("needs: part", "needs: [build]"))[0])
        self.assertIn("which does not run always", self.found(CHECK.replace("if: always()", "if: success()"))[0])
        self.assertIn("which does not run always", self.found(CHECK.replace("    if: always()\n", ""))[0])
        self.assertIn('which is not required: "Tests".', self.found(required=("Build",), not_required=(PARTS, "Tests | it is slow"))[0])
        self.assertEqual([], self.found(CHECK.replace("needs: part", "needs: [build, part]")))

    def test_a_job_that_is_left_out_below_the_top_of_a_stack_needs_the_check_of_the_full_run(self):
        check = CHECK.replace("if: always()", "if: ${{ always() && needs.stack.outputs.full_run != 'skip' }}")
        self.assertIn("which does not run always", self.found(check)[0])
        full = "\n  full-run: {name: \"Full run${{ github.event_name != 'pull_request' && ' outside' || '' }}\"}\n"
        self.assertEqual([], self.found(check.rstrip("\n") + full, required=("Build", "Tests", "Full run")))

    def test_a_job_whose_values_are_known_only_in_the_run_is_listed_as_its_workflow_writes_it(self):
        check = CHECK.replace("part: [1, 2]", "part: ${{ fromJSON(needs.build.outputs.parts) }}")
        self.assertEqual([], self.found(check))
        self.assertIn("Tests, part ${{ matrix.part }}", self.found(check, not_required=())[0])

    def test_a_job_that_calls_a_workflow_reports_the_checks_of_that_workflow(self):
        found = self.found(call="on: pull_request\njobs: {all: {name: All, uses: ./.github/workflows/nightly.yml}}\n")
        self.assertIn("although these checks failed: \"All / Long tests\".", found[0])

    def test_include_and_exclude_of_a_matrix_change_the_jobs_as_github_does(self):
        matrix = "jobs:\n  a:\n    name: ${{ matrix.api }} ${{ matrix.size }}\n    strategy:\n      matrix: "
        self.assertEqual({"29 a", "29 b", "36 a", "36 b"}, self.names(matrix + "{api: [29, 36], size: [a, b]}\n"))
        self.assertEqual({"29 a", "29 b", "36 b"}, self.names(matrix + "{api: [29, 36], size: [a, b], exclude: [{api: 36, size: a}]}\n"))
        self.assertEqual({"29 a", "29 b"}, self.names(matrix + "{api: [29, 36], size: [a, b], exclude: [{api: 36}]}\n"))
        self.assertEqual({"29 a", "36 b"}, self.names(matrix + "{api: [29], size: [a], include: [{api: 36, size: b}]}\n"))
        self.assertEqual({"29 c", "36 c"}, self.names(matrix + "{api: [29, 36], include: [{size: c}]}\n"))
        self.assertEqual({"29 c", "36 d"}, self.names(matrix + "{include: [{api: 29, size: c}, {api: 36, size: d}]}\n"))


if __name__ == "__main__":
    unittest.main()
