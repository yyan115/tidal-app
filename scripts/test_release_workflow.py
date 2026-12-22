import gzip
import hashlib
import os
import pathlib
import stat
import subprocess
import tempfile
import unittest

import yaml

WORKFLOW = pathlib.Path(__file__).resolve().parent.parent / ".github" / "workflows" / "release.yml"


VERSION = "9.8.7"
APK = f"opentune-{VERSION}.apk"
MAPPING = f"opentune-{VERSION}-mapping.txt.gz"
PROVENANCE = f"opentune-{VERSION}.apk.sigstore.json"
# Stands in for the GitHub CLI: it records its arguments and fails when GH_FAIL is set.
GH_STUB = """#!/bin/sh
echo "$@" >> "$GH_LOG"
if [ -n "$GH_FAIL" ] && [ "$1 $2" = "$GH_FAIL" ]; then exit 1; fi
"""


class ReleaseWorkflow(unittest.TestCase):
    """The release workflow replaces a draft of the same version from an earlier run, and it never deletes a published release."""

    def setUp(self):
        self.jobs = yaml.safe_load(WORKFLOW.read_text(encoding="utf-8"))["jobs"]
        steps = [step for job in self.jobs.values() for step in job.get("steps") or []]
        self.create = next(step for step in steps if step.get("name") == "Create the draft")["run"]
        self.check = next(step for step in steps if step.get("name") == "Check the version")["run"]

    def test_only_a_draft_is_deleted(self):
        lines = [line.strip() for line in self.create.splitlines()]
        deletes = [index for index, line in enumerate(lines) if "gh release delete" in line]
        self.assertEqual(1, len(deletes))
        condition = lines[deletes[0] - 1]
        self.assertTrue(condition.startswith("if "), condition)
        self.assertIn("--json isDraft", condition)
        self.assertTrue(condition.endswith('= "true" ]; then'), condition)
        self.assertEqual("fi", lines[deletes[0] + 1])

    def test_the_draft_is_deleted_before_the_new_one_is_created(self):
        self.assertLess(self.create.index("gh release delete"), self.create.index("gh release create"))

    def test_no_tag_is_deleted(self):
        self.assertNotIn("--cleanup-tag", self.create)

    def test_a_published_version_stops_the_run_before_anything_is_built(self):
        self.assertIn("refs/tags/v$VERSION", self.check)
        self.assertIn("exit 1", self.check)

    def test_the_new_release_is_a_draft(self):
        self.assertIn("--draft", self.create)

    def test_the_files_are_verified_in_a_job_of_their_own_that_runs_in_every_run(self):
        verify = self.jobs["verify"]
        self.assertEqual("Verify the release files", verify["name"])
        self.assertEqual("upgrade", verify["needs"])
        self.assertNotIn("if", verify)
        self.assertEqual({"contents": "read"}, verify["permissions"])
        self.assertNotIn("Verify the files", [step.get("name") for step in self.jobs["publish"]["steps"]])

    def test_a_dry_run_reaches_the_verification(self):
        self.assertNotIn("if", self.jobs["upgrade"])
        self.assertNotIn("dry_run", str(self.jobs["verify"]))

    def test_the_draft_is_created_only_after_the_verification_and_only_by_a_real_run_on_main(self):
        publish = self.jobs["publish"]
        self.assertEqual("verify", publish["needs"])
        self.assertIn("!inputs.dry_run", publish["if"])
        self.assertIn("github.ref == 'refs/heads/main'", publish["if"])
        self.assertEqual({"contents": "write"}, publish["permissions"])

    def test_only_the_build_and_the_publish_job_can_write(self):
        for name in ("nightly", "check", "upgrade", "verify"):
            self.assertNotIn("write", (self.jobs[name].get("permissions") or {}).values(), name)

    def test_nothing_is_checked_or_built_before_the_nightly_run_of_the_commit_is_known_to_be_green(self):
        self.assertNotIn("needs", self.jobs["nightly"])
        self.assertNotIn("if", self.jobs["nightly"])
        self.assertNotIn("continue-on-error", str(self.jobs["nightly"]))
        self.assertEqual("nightly", self.jobs["check"]["needs"])
        self.assertEqual("check", self.jobs["build"]["needs"])
        # The steps of the later jobs run only after a success of the job that they need, unless a condition says otherwise.
        for name in ("check", "build", "upgrade", "verify", "publish"):
            self.assertNotRegex(str(self.jobs[name].get("if", "")), r"always\(\)|cancelled\(\)|failure\(\)", name)

    def test_the_nightly_run_is_read_with_the_permission_to_read_runs_and_no_other(self):
        self.assertEqual({"contents": "read", "actions": "read"}, self.jobs["nightly"]["permissions"])

    def test_a_release_without_a_green_nightly_run_stops_and_a_dry_run_says_so(self):
        step = self.step("nightly", "Check the nightly run")
        for refused, dry_run, code, shown in ((False, "false", 0, "run 7 is green"), (True, "false", 1, "::error title=Nightly run::error: no nightly run"),
                                              (True, "", 1, "::error title=Nightly run::error: no nightly run"),
                                              (True, "true", 0, "::warning title=Nightly run::A release would stop here. error: no nightly run")):
            with self.subTest(refused=refused, dry_run=dry_run), tempfile.TemporaryDirectory() as directory:
                script = pathlib.Path(directory) / "scripts" / "release.py"
                script.parent.mkdir()
                script.write_text("import sys\nassert sys.argv[1:] == ['nightly', 'abc123'], sys.argv\n"
                                  + ("sys.exit('error: no nightly run')\n" if refused else "print('run 7 is green')\n"))
                result, _ = self.run_step(step, directory, {"DRY_RUN": dry_run})
                self.assertEqual(code, result.returncode, result.stdout + result.stderr)
                self.assertEqual(shown, result.stdout.strip())

    def test_a_release_with_a_weak_library_in_the_app_stops_and_a_dry_run_says_so(self):
        step = self.step("nightly", "Ask OSV about the libraries")
        for weak, dry_run, code, shown in ((False, "false", 0, "No library of the app stops a release."), (True, "false", 1, "::error::weak"), (True, "", 1, "::error::weak"),
                                           (True, "true", 0, "::error::weak\n::warning title=Weak library in the app::A release would stop here.")):
            with self.subTest(weak=weak, dry_run=dry_run), tempfile.TemporaryDirectory() as directory:
                script = pathlib.Path(directory) / "scripts" / "known_weaknesses.py"
                script.parent.mkdir()
                script.write_text("import sys\n" + ("print('::error::weak')\nsys.exit(1)\n" if weak else ""))
                result, _ = self.run_step(step, directory, {"DRY_RUN": dry_run})
                self.assertEqual(code, result.returncode, result.stdout + result.stderr)
                self.assertEqual(shown, result.stdout.strip())

    def test_the_description_of_a_release_names_the_nightly_run_and_the_check_of_the_service(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        description = text[text.index("# Cutting a release"):text.index("# Testing a change")]
        for part in ("gh workflow run nightly.yml --ref main", "scripts/release.py nightly COMMIT", "scripts/release.py checked X.Y.Z", "scripts/tidal_service_check.py login"):
            self.assertIn(part, description)

    def step(self, job, name):
        return next(step for step in self.jobs[job]["steps"] if step.get("name") == name)

    def index(self, job, name):
        return [step.get("name") for step in self.jobs[job]["steps"]].index(name)

    def run_step(self, step, directory, environment=None, fail=None):
        """Runs the script of a step in [directory] the way GitHub does, with a stand-in for gh. Returns the result and the calls of gh."""
        directory = pathlib.Path(directory)
        stubs = directory / "stubs"
        stubs.mkdir(exist_ok=True)
        gh = stubs / "gh"
        gh.write_text(GH_STUB)
        gh.chmod(gh.stat().st_mode | stat.S_IEXEC)
        log = directory / "gh.log"
        env = dict(os.environ, PATH=f"{stubs}:{os.environ['PATH']}", GH_LOG=str(log), GH_FAIL=fail or "", VERSION=VERSION,
                   GITHUB_REPOSITORY="owner/app", GITHUB_SHA="abc123", RUNNER_TEMP=str(directory), **(environment or {}))
        cwd = directory / step["working-directory"] if "working-directory" in step else directory
        result = subprocess.run(["bash", "-e", "-c", step["run"]], cwd=cwd, env=env, capture_output=True, text=True)
        return result, log.read_text().splitlines() if log.exists() else []

    def release_files(self, directory, folder):
        """The files of a release in [folder] with the content of each, SHA256SUMS written by the step of the workflow."""
        files = pathlib.Path(directory) / folder
        files.mkdir(parents=True)
        for name in (APK, MAPPING, PROVENANCE):
            (files / name).write_text(f"content of {name}\n")
        return files

    def test_the_build_keeps_the_mapping_file_of_the_apk_it_builds(self):
        prepare = self.step("build", "Verify signature and prepare files")["run"]
        self.assertIn('app/build/outputs/mapping/release/mapping.txt > "dist/opentune-$VERSION-mapping.txt.gz"', prepare)
        self.assertIn('cp app/build/outputs/apk/release/app-release.apk "dist/opentune-$VERSION.apk"', prepare)
        self.assertEqual("scripts/gradle_with_retry.sh --no-daemon :app:assembleRelease", self.step("build", "Build signed release")["run"])

    def test_the_mapping_file_is_compressed_the_same_way_every_time(self):
        line = next(line.strip() for line in self.step("build", "Verify signature and prepare files")["run"].splitlines() if "gzip" in line)
        self.assertIn("gzip -n -9", line)
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            mapping = root / "app/build/outputs/mapping/release/mapping.txt"
            mapping.parent.mkdir(parents=True)
            mapping.write_text("a.B -> c:\n" * 1000)
            (root / "dist").mkdir()
            environment = dict(os.environ, VERSION=VERSION)
            packed = []
            for name in ("first", "second"):
                subprocess.run(["bash", "-e", "-c", line], cwd=root, env=environment, check=True)
                target = root / "dist" / MAPPING
                packed.append(target.read_bytes())
                mapping.touch()
                target.rename(root / name)
            self.assertEqual(packed[0], packed[1])
            self.assertEqual(mapping.read_bytes(), gzip.decompress(packed[0]))
            self.assertNotIn(b"mapping.txt", packed[0][:20])

    def test_the_provenance_file_is_the_bundle_of_the_attestation_of_the_apk(self):
        attest = self.step("build", "Attest build provenance")
        self.assertEqual("attest", attest["id"])
        self.assertEqual("dist/*.apk", attest["with"]["subject-path"])
        add = self.step("build", "Add and verify the provenance file")
        self.assertEqual("${{ steps.attest.outputs.bundle-path }}", add["env"]["BUNDLE"])
        self.assertIn('cp "$BUNDLE" "dist/opentune-$VERSION.apk.sigstore.json"', add["run"])

    def test_the_apk_is_verified_against_the_provenance_file_before_the_files_are_uploaded(self):
        verify = self.index("build", "Add and verify the provenance file")
        self.assertLess(self.index("build", "Attest build provenance"), verify)
        self.assertLess(verify, self.index("build", "Write SHA256SUMS"))
        self.assertLess(verify, next(index for index, step in enumerate(self.jobs["build"]["steps"]) if "upload-artifact" in step.get("uses", "")))
        with tempfile.TemporaryDirectory() as directory:
            self.release_files(directory, "dist")
            bundle = pathlib.Path(directory) / "bundle.json"
            bundle.write_text("{}")
            step = self.step("build", "Add and verify the provenance file")
            result, calls = self.run_step(step, directory, {"BUNDLE": str(bundle)})
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([f"attestation verify dist/{APK} --bundle dist/{PROVENANCE} --repo owner/app"], calls)

    def test_a_provenance_file_that_does_not_verify_stops_the_build(self):
        with tempfile.TemporaryDirectory() as directory:
            self.release_files(directory, "dist")
            bundle = pathlib.Path(directory) / "bundle.json"
            bundle.write_text("{}")
            result, _ = self.run_step(self.step("build", "Add and verify the provenance file"), directory,
                                      {"BUNDLE": str(bundle)}, fail="attestation verify")
            self.assertNotEqual(0, result.returncode)

    def test_a_missing_or_empty_bundle_stops_the_build(self):
        with tempfile.TemporaryDirectory() as directory:
            self.release_files(directory, "dist")
            empty = pathlib.Path(directory) / "empty.json"
            empty.write_text("")
            for bundle in (empty, pathlib.Path(directory) / "missing.json"):
                result, calls = self.run_step(self.step("build", "Add and verify the provenance file"), directory, {"BUNDLE": str(bundle)})
                self.assertNotEqual(0, result.returncode, bundle)
                self.assertEqual([], calls)

    def test_sha256sums_lists_every_file_of_the_release_except_itself(self):
        with tempfile.TemporaryDirectory() as directory:
            files = self.release_files(directory, "dist")
            result, _ = self.run_step(self.step("build", "Write SHA256SUMS"), directory)
            self.assertEqual(0, result.returncode, result.stderr)
            listed = {}
            for line in (files / "SHA256SUMS").read_text().splitlines():
                digest, name = line.split("  ")
                listed[name.removeprefix("./")] = digest
            self.assertEqual({APK, MAPPING, PROVENANCE}, set(listed))
            for name, digest in listed.items():
                self.assertEqual(hashlib.sha256((files / name).read_bytes()).hexdigest(), digest)

    def test_sha256sums_is_written_after_the_last_file_is_in_dist(self):
        sums = self.index("build", "Write SHA256SUMS")
        for name in ("Verify signature and prepare files", "Attest build provenance", "Add and verify the provenance file"):
            self.assertLess(self.index("build", name), sums)

    def test_the_verification_job_checks_the_sums_the_coverage_and_the_provenance_file(self):
        step = self.step("verify", "Verify the files")
        with tempfile.TemporaryDirectory() as directory:
            files = self.release_files(directory, "release/dist")
            self.run_step(self.step("build", "Write SHA256SUMS"), pathlib.Path(directory) / "release")
            result, calls = self.run_step(step, directory)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual([f"attestation verify {APK} --bundle {PROVENANCE} --repo owner/app"], calls)
            result, _ = self.run_step(step, directory, fail="attestation verify")
            self.assertNotEqual(0, result.returncode)
            (files / MAPPING).write_text("changed\n")
            result, _ = self.run_step(step, directory)
            self.assertNotEqual(0, result.returncode)

    def test_a_release_whose_sums_leave_out_a_file_is_not_created(self):
        with tempfile.TemporaryDirectory() as directory:
            files = self.release_files(directory, "release/dist")
            self.run_step(self.step("build", "Write SHA256SUMS"), pathlib.Path(directory) / "release")
            sums = files / "SHA256SUMS"
            sums.write_text("".join(line + "\n" for line in sums.read_text().splitlines() if MAPPING not in line))
            result, calls = self.run_step(self.step("verify", "Verify the files"), directory)
            self.assertNotEqual(0, result.returncode)
            self.assertEqual([], calls)

    def test_the_release_page_gets_every_file_of_dist_and_the_release_is_a_draft(self):
        with tempfile.TemporaryDirectory() as directory:
            files = self.release_files(directory, "release/dist")
            self.run_step(self.step("build", "Write SHA256SUMS"), pathlib.Path(directory) / "release")
            result, calls = self.run_step(self.step("publish", "Create the draft"), directory)
            self.assertEqual(0, result.returncode, result.stderr)
            create = next(call.split() for call in calls if call.startswith("release create"))
            for name in (APK, MAPPING, PROVENANCE, "SHA256SUMS"):
                self.assertIn(f"release/dist/{name}", create)
            self.assertEqual(sorted(f"release/dist/{path.name}" for path in files.iterdir()), sorted(arg for arg in create if arg.startswith("release/dist/")))
            self.assertIn("--draft", create)
            self.assertFalse(any("--draft=false" in call or call.startswith("release edit") for call in calls))

    def test_the_build_uploads_the_whole_dist_folder(self):
        upload = next(step for step in self.jobs["build"]["steps"] if "upload-artifact" in step.get("uses", ""))
        self.assertIn("dist", upload["with"]["path"].split())

    def test_nothing_in_the_workflow_publishes_a_release(self):
        for job in self.jobs.values():
            for step in job.get("steps") or []:
                self.assertNotIn("--draft=false", step.get("run", ""))
                self.assertNotIn("gh release edit", step.get("run", ""))


if __name__ == "__main__":
    unittest.main()
