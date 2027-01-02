import contextlib
import io
import json
import os
import pathlib
import re
import tempfile
import unittest
from unittest import mock

import yaml

import night_side

ROOT = pathlib.Path(__file__).resolve().parent.parent


class GitHub:
    """A stand-in with the runs that keep a record, by the name of the record."""

    def __init__(self, records: dict[str, list[tuple[int, str]]]):
        self.records = records

    def items(self, path, key):
        name = re.fullmatch(r"actions/artifacts\?name=test-record-on-its-side-(\w+-part-\d)&per_page=100", path).group(1)
        assert key == "artifacts"
        return [{"created_at": "2026-01-02T05:00:00Z", "workflow_run": {"id": run, "head_branch": branch}} for run, branch in self.records.get(name, [])]


class Side(unittest.TestCase):
    def test_two_nights_one_after_the_other_have_both_devices_also_over_the_end_of_a_month(self):
        for first, second in (("2026-01-02", "2026-01-03"), ("2026-01-31", "2026-02-01"), ("2026-12-31", "2027-01-01"), ("2028-02-28", "2028-02-29")):
            self.assertEqual({"phone", "tablet"}, set(night_side.chosen(first, "") + night_side.chosen(second, "by the day")))

    def test_a_run_by_hand_has_the_device_that_it_asks_for(self):
        for day in ("2026-01-02", "2026-01-03"):
            self.assertEqual(["phone"], night_side.chosen(day, "phone"))
            self.assertEqual(["tablet"], night_side.chosen(day, "tablet"))
            self.assertEqual(["phone", "tablet"], night_side.chosen(day, "both"))

    def test_the_record_names_the_device_of_this_run_and_the_last_run_of_each_before_it(self):
        main = [(9, "main"), (7, "main"), (5, "main")]
        said = night_side.record(GitHub({"phone-part-1": main, "phone-part-2": main}), "o/r", 9).splitlines()
        self.assertEqual("On its side in this run: phone.", said[0])
        self.assertTrue(said[1].endswith("2026-01-02, https://github.com/o/r/actions/runs/7"), said[1])
        self.assertEqual("- The tablet before this run: in no run whose records are kept", said[2])

    def test_a_run_with_one_part_and_a_run_of_another_branch_count_for_nothing(self):
        github = GitHub({"tablet-part-1": [(8, "main"), (6, "trial"), (4, "main")], "tablet-part-2": [(6, "trial"), (4, "main")]})
        self.assertEqual({4: "2026-01-02"}, night_side.runs(github, "tablet"))
        self.assertIn("On its side in this run: no device.", night_side.record(github, "o/r", 8))

    def test_the_choice_goes_to_the_workflow(self):
        with tempfile.TemporaryDirectory() as folder:
            output, summary = pathlib.Path(folder, "output"), pathlib.Path(folder, "summary")
            environment = {"SIDE": "both", "GITHUB_OUTPUT": str(output), "GITHUB_STEP_SUMMARY": str(summary)}
            with mock.patch.dict(os.environ, environment), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, night_side.main(["choose"]))
            self.assertEqual(["phone", "tablet"], json.loads(output.read_text(encoding="utf-8").removeprefix("devices=")))
            self.assertIn("On its side in this run: phone and tablet.", summary.read_text(encoding="utf-8"))

    def test_the_night_asks_for_the_choice_the_job_takes_it_and_the_record_names_it(self):
        nightly = yaml.safe_load((ROOT / ".github" / "workflows" / "nightly.yml").read_text(encoding="utf-8"))
        start, job, record = (nightly["jobs"][name] for name in ("start", "device-on-its-side", "flaky-tests"))
        step = next(step for step in start["steps"] if step.get("run") == "python3 scripts/night_side.py choose")
        self.assertEqual("${{ inputs.side }}", step["env"]["SIDE"])
        self.assertEqual(f"${{{{ steps.{step['id']}.outputs.devices }}}}", start["outputs"]["on_its_side"])
        self.assertEqual({"device": "${{ fromJSON(needs.start.outputs.on_its_side) }}", "part": list(night_side.PARTS)}, job["strategy"]["matrix"])
        kept = [step["with"]["name"] for step in job["steps"] if step.get("with", {}).get("name", "").startswith("test-record-")]
        self.assertEqual(["test-record-on-its-side-${{ matrix.device }}-part-${{ matrix.part }}"], kept)
        self.assertIn("device-on-its-side", record["needs"])
        self.assertEqual("always()", next(step for step in record["steps"] if step.get("run") == "python3 scripts/night_side.py record")["if"])
        side = nightly[True]["workflow_dispatch"]["inputs"]["side"]
        self.assertEqual((["by the day", *night_side.DEVICES, "both"], "by the day"), (side["options"], side["default"]))


if __name__ == "__main__":
    unittest.main()
