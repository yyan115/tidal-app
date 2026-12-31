"""The device jobs of a night, and the ones that a night lacks.

The nightly run has a job for each part of each pair of an Android version and a screen, such as "Android 29, small phone, part 1 of 2"
(.github/workflows/nightly.yml). The names of the jobs that a run has to have are read from the matrix of the workflow at the commit of the run, so that a
missing version, screen, pair or part is found, and a night from before the parts is held to its own matrix. A night is green only when every one of
these jobs passed, so scripts/nightly_state.py and scripts/release.py ask here.
"""
import functools
import itertools
import re

import yaml

WORKFLOW = ".github/workflows/nightly.yml"
# Every device job of a night, with or without parts.
DEVICE_JOB = re.compile(r"^Android [\d.]+, ")
# The job that decides whether a night runs (scripts/night_start.py), and the step that it has when the schedule leaves a night out.
START_JOB = "Start of the night"
LEFT_OUT = "Leave the night out, a whole one has run on this commit today"
EXPRESSION = re.compile(r"\$\{\{\s*matrix\.([\w.]+)\s*\}\}")


def expected_jobs(workflow: str) -> list[str]:
    """The names of the device jobs that a run of the workflow has, from the text of its file. A text that does not give them raises ValueError."""
    try:
        job = yaml.safe_load(workflow)["jobs"]["device"]
        matrix = job["strategy"]["matrix"]
        if {"include", "exclude"} & set(matrix):
            raise ValueError("The matrix of the device jobs has include or exclude, which this script does not write out.")
        names = []
        for values in itertools.product(*matrix.values()):
            chosen = dict(zip(matrix, values))
            names.append(EXPRESSION.sub(lambda found: str(functools.reduce(lambda value, key: value[key], found.group(1).split("."), chosen)), job["name"]))
    except (yaml.YAMLError, KeyError, TypeError) as error:
        raise ValueError(f"The device jobs of the workflow cannot be read ({type(error).__name__}: {error}).") from None
    if not names:
        raise ValueError("The workflow has no device job.")
    return names


def left_out(jobs: list[dict]) -> bool:
    """Whether a run of the workflow ran no night, because a whole night had run on the same commit that day and the schedule left it out."""
    return any(job.get("name") == START_JOB and any(step.get("name") == LEFT_OUT and step.get("conclusion") == "success" for step in job.get("steps") or [])
               for job in jobs)


def missing_jobs(jobs: list[dict], expected: list[str]) -> list[str]:
    """The expected device jobs that a list of the jobs of a night lacks or that did not pass."""
    passed = {str(job["name"]) for job in jobs if job.get("conclusion") == "success"}
    return [name for name in expected if name not in passed]
