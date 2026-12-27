"""A workflow that GitHub cannot start has no job, so no check of it ever fails: its checks do not come, and only an email says why. These rules hold what can be told from
the files alone. scripts/check_startups.py finds in the night what they cannot tell."""
import pathlib
import tempfile
import unittest

import yaml

ROOT = pathlib.Path(__file__).resolve().parent.parent
WORKFLOWS = ROOT / ".github" / "workflows"
# The events that GitHub starts on a public repository, from https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows. A name that
# is not here starts nothing.
EVENTS = {"branch_protection_rule", "check_run", "check_suite", "create", "delete", "deployment", "deployment_status", "discussion", "discussion_comment", "fork", "gollum",
          "image_version", "issue_comment", "issues", "label", "merge_group", "milestone", "page_build", "public", "pull_request", "pull_request_review",
          "pull_request_review_comment", "push", "registry_package", "release", "repository_dispatch", "schedule", "status", "watch", "workflow_call", "workflow_dispatch",
          "workflow_run"}
# The events that GitHub documents and blocks here, with the reason and what to use.
BLOCKED = {"pull_request_target": "GitHub blocks it on a public repository unless a policy of the repository allows it, and every run ends with startup_failure "
                                  "(https://docs.github.com/en/actions/concepts/about-actions-policies). Use pull_request without permissions, and a workflow on "
                                  "workflow_run for what has to write."}
# The permissions of the token of a workflow and their levels, from https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax. A name or a level that
# is not here makes the file one that GitHub cannot read.
LEVELS = ("none", "read", "write")
SCOPES = {**{scope: LEVELS for scope in ("actions", "artifact-metadata", "attestations", "checks", "code-quality", "contents", "deployments", "discussions", "issues",
                                         "packages", "pages", "pull-requests", "security-events", "statuses")},
          "copilot-requests": ("none", "write"), "id-token": ("none", "write"), "models": ("none", "read"), "vulnerability-alerts": ("none", "read")}
# The words that stand for all permissions at once.
ALL = {"read-all": "read", "write-all": "write"}


def events_of(workflow: dict) -> dict:
    """The events that start a workflow with their settings. The key "on" is the word for true in YAML."""
    found = workflow.get("on", workflow.get(True)) or {}
    if isinstance(found, str):
        return {found: None}
    return {name: None for name in found} if isinstance(found, list) else found


def granted(permissions) -> dict[str, int] | None:
    """The level of each permission of a block, and None for a block that GitHub cannot read."""
    if isinstance(permissions, str):
        return {scope: LEVELS.index(ALL[permissions]) for scope in SCOPES} if permissions in ALL else None
    if not isinstance(permissions, dict) or any(level not in SCOPES.get(scope, ()) for scope, level in permissions.items()):
        return None
    return {scope: LEVELS.index(level) for scope, level in permissions.items()}


def asked_by(workflow: dict) -> dict[str, int]:
    """The highest level of each permission that the workflow or one of its jobs asks for."""
    found: dict[str, int] = {}
    for part in (workflow, *workflow["jobs"].values()):
        for scope, level in (granted(part.get("permissions", {})) or {}).items():
            found[scope] = max(level, found.get(scope, 0))
    return found


def problems(folder: pathlib.Path) -> list[str]:
    """Why a workflow of the folder would not start, or could end so that nobody learns of it. An empty list without any."""
    workflows = {path.name: yaml.safe_load(path.read_text(encoding="utf-8")) for path in sorted([*folder.glob("*.yml"), *folder.glob("*.yaml")])}
    named = {workflow.get("name") for workflow in workflows.values()}
    found = []
    for file, workflow in workflows.items():
        if not workflow.get("name"):
            found.append(f"{file} has no name. GitHub names a failed run by the path of its file then, as it does for a file that it cannot read.")
        for event, settings in events_of(workflow).items():
            if event in BLOCKED:
                found.append(f"{file} starts on {event}. {BLOCKED[event]}")
            elif event not in EVENTS:
                found.append(f"{file} starts on {event}, which is no event of GitHub.")
            elif event == "workflow_run":
                found += [f"{file} waits for the workflow '{name}', which no file here has, so it never starts." for name in settings["workflows"] if name not in named]
        jobs = workflow.get("jobs") or {}
        for where, part in ((file, workflow), *((f"{file}:{key}", job) for key, job in jobs.items())):
            if "permissions" in part and granted(part["permissions"]) is None:
                found.append(f"{where} has permissions that GitHub does not know: {part['permissions']}.")
        for key, job in jobs.items():
            called = str(job.get("uses", ""))
            if not called.startswith("./"):
                continue
            # A called workflow gets no permission that the calling job does not have, and the run does not start when it asks for more.
            given = granted(job.get("permissions", workflow.get("permissions", {}))) or {}
            more = sorted(scope for scope, level in asked_by(workflows[pathlib.PurePath(called).name]).items() if level > given.get(scope, 0))
            if more:
                found.append(f"{file}:{key} calls {pathlib.PurePath(called).name}, which asks for more than the job gives it: {', '.join(more)}.")
    return found


class Workflows(unittest.TestCase):
    def test_every_workflow_of_the_project_can_start_on_this_repository(self):
        found = problems(WORKFLOWS)
        self.assertEqual([], found, "\n" + "\n".join(found))

    def test_no_workflow_starts_on_pull_request_target(self):
        # The rule above says the same for all blocked events. This one keeps its own name, so that a failure names the event.
        for path in sorted(WORKFLOWS.glob("*.y*ml")):
            self.assertNotIn("pull_request_target", events_of(yaml.safe_load(path.read_text(encoding="utf-8"))), f"{path.name}: {BLOCKED['pull_request_target']}")


class Rules(unittest.TestCase):
    """The rules on workflows that each test writes."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = pathlib.Path(folder.name)

    def found(self, **files: str) -> list[str]:
        for name, text in files.items():
            (self.folder / f"{name}.yml").write_text(text, encoding="utf-8")
        return problems(self.folder)

    def test_pull_request_target_is_refused_in_every_form_with_the_reason(self):
        for events in ("pull_request_target", "[push, pull_request_target]", "{pull_request_target: {types: [edited]}}"):
            (found,) = self.found(a=f"name: A\non: {events}\njobs: {{}}\n")
            self.assertIn("a.yml starts on pull_request_target. GitHub blocks it on a public repository", found)
            self.assertIn("startup_failure", found)

    def test_an_event_that_github_does_not_have_is_found(self):
        (found,) = self.found(a="name: A\non: pull_requests\njobs: {}\n")
        self.assertEqual("a.yml starts on pull_requests, which is no event of GitHub.", found)
        self.assertEqual([], self.found(a="name: A\non: [push, pull_request, schedule, workflow_dispatch]\njobs: {}\n"))

    def test_a_workflow_that_waits_for_a_name_that_no_file_has_is_found(self):
        waits = "name: B\non: {workflow_run: {workflows: [A, Cheks], types: [completed]}}\njobs: {}\n"
        (found,) = self.found(a="name: A\non: push\njobs: {}\n", b=waits)
        self.assertIn("b.yml waits for the workflow 'Cheks'", found)

    def test_a_workflow_without_a_name_is_found(self):
        (found,) = self.found(a="on: push\njobs: {}\n")
        self.assertIn("a.yml has no name.", found)

    def test_a_permission_or_a_level_that_github_does_not_know_is_found_in_the_workflow_and_in_a_job(self):
        for wrong in ("{statues: write}", "{contents: admin}", "{id-token: read}", "read", "[contents]"):
            (found,) = self.found(a=f"name: A\non: push\npermissions: {wrong}\njobs: {{}}\n")
            self.assertIn("a.yml has permissions that GitHub does not know", found, wrong)
            (found,) = self.found(a=f"name: A\non: push\njobs: {{b: {{permissions: {wrong}}}}}\n")
            self.assertIn("a.yml:b has permissions that GitHub does not know", found, wrong)
        for right in ("{}", "read-all", "write-all", "{contents: read, statuses: write, id-token: write, vulnerability-alerts: read, models: read}"):
            self.assertEqual([], self.found(a=f"name: A\non: push\npermissions: {right}\njobs: {{}}\n"), right)

    def test_a_called_workflow_that_asks_for_more_than_the_calling_job_gives_is_found(self):
        called = "name: Called\non: {workflow_call: }\npermissions: {contents: read}\njobs: {one: {permissions: {contents: read, actions: read}}}\n"
        caller = "name: Caller\non: push\njobs: {all: {uses: ./.github/workflows/called.yml, permissions: %s}}\n"
        for given, missing in (("{contents: read}", "actions"), ("{actions: read}", "contents"), ("{}", "actions, contents"), ("{contents: read, actions: none}", "actions")):
            (found,) = self.found(called=called, caller=caller % given)
            self.assertIn(f"caller.yml:all calls called.yml, which asks for more than the job gives it: {missing}.", found, given)
        for given in ("{contents: read, actions: read}", "{contents: write, actions: write}", "read-all", "write-all"):
            self.assertEqual([], self.found(called=called, caller=caller % given), given)
        # The job takes the permissions of its workflow when it names none.
        workflow = "name: Caller\non: push\npermissions: %s\njobs: {all: {uses: ./.github/workflows/called.yml}}\n"
        self.assertEqual([], self.found(called=called, caller=workflow % "read-all"))
        self.assertEqual(1, len(self.found(called=called, caller=workflow % "{}")))


if __name__ == "__main__":
    unittest.main()