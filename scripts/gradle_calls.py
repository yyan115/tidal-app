#!/usr/bin/env python3
"""Lists the Gradle tasks that the workflows of GitHub run, for scripts/update_locked_libraries.sh, which resolves the libraries of all of them.

The tasks are read from the commands of every workflow in .github/workflows and of every shared action in .github/actions, and from the scripts in
scripts that these commands start. A task that takes a part of its name from the matrix of its job stands for one task for each value. A call that
this script cannot read ends it with an error that names the line, so that no job runs a call whose libraries are missing from the lists.

Usage: scripts/gradle_calls.py [--other-kotlin]
Prints the tasks on one line. With --other-kotlin it prints those of the workflows that change the version of Kotlin with scripts/kotlin_for_codeql.sh
before they build, and without it those of all other workflows and of the shared actions.
"""
import ast
import pathlib
import re
import shlex
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import requested_tasks  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parent.parent
OTHER_KOTLIN = "kotlin_for_codeql.sh"
STARTS_GRADLE = re.compile(r"gradle_with_retry\.sh|\bgradlew\b|(?<![\w./@-])gradle(?=\s+[:-])")
EXPRESSION = re.compile(r"\$\{\{\s*(.*?)\s*\}\}")
# A task with its path, such as :app:lintDebug. The name can hold a value of the matrix, or a variable of the shell, which cannot be read.
TASK = re.compile(r"(?<![\w}$/.:]):(?:[\w-]|\$\{?\w+\}?)+:(?:[\w-]|\{\{[\w.]+\}\}|\$\{?\w+\}?)+")
SCRIPT = re.compile(r"[\w-]+\.(?:sh|py)\b")
END_OF_COMMAND = re.compile(r"[|&;<>()]+")
FLAGS = {"--no-daemon", "--daemon", "--no-build-cache", "--continue", "--offline", "--rerun", "--rerun-tasks"}
# Options that are followed by a word that is no task to run.
WITH_A_WORD = {"-x", "--exclude-task", "--tests"}
# The tasks of a run of the workflow Build on request. It stands for every task that can be requested.
REQUESTED = "${requested[@]}"
# A property of the project can add libraries to a build. These do not.
PROPERTIES = re.compile(r"android\.testInstrumentationRunnerArguments\..+|pictures\w+|fuzzDuration|libraryLocks|unitTestPart|coverageOfTheAppTests")


class Unreadable(Exception):
    """A call of Gradle that this script cannot read."""


def commands(text: str, python: bool = False) -> list[tuple[int, str]]:
    """The lines of a file without its comments, each with its number. A line that goes on in the next one is one line."""
    if python:
        # Only the texts of a Python file can hold a command, and the description of a function is none.
        tree = ast.parse(text)
        described = {id(node.body[0].value) for node in ast.walk(tree)
                     if isinstance(node, (ast.Module, ast.ClassDef, ast.FunctionDef)) and node.body and isinstance(node.body[0], ast.Expr)}
        return [(node.lineno, line) for node in ast.walk(tree) if isinstance(node, ast.Constant) and isinstance(node.value, str) and id(node) not in described
                for line in node.value.splitlines()]
    found, start, whole = [], 0, ""
    for number, line in enumerate(text.splitlines(), 1):
        if line.lstrip().startswith("#"):
            continue
        start = start or number
        whole += line.removesuffix("\\")
        if not line.endswith("\\"):
            found.append((start, whole))
            start, whole = 0, ""
    return found


def of_the_matrix(task: str, text: str) -> list[str]:
    """The tasks that a name with a value of the matrix stands for."""
    variable = re.search(r"\{\{matrix\.(\w+)\}\}", task)
    if not variable:
        if "$" in task or "{" in task:
            raise Unreadable(f"the task {task} has a variable that is not a value of the matrix")
        return [task]
    values = re.search(rf"^\s+{variable.group(1)}: \[(.+)\]$", text, re.MULTILINE)
    if not values:
        raise Unreadable(f"the matrix has no list for the task {task}")
    return [name for value in values.group(1).split(",") for name in of_the_matrix(task.replace(variable.group(), value.strip(" \"'")), text)]


def with_a_path(line: str) -> list[str]:
    """The tasks of a line that are written with their path. A task that the line leaves out is none of them."""
    found = TASK.findall(re.sub(r"(?:-x|--exclude-task)\s+\S+", "", line))
    for task in found:
        if "$" in task:
            raise Unreadable(f"the task {task} has a variable of the shell")
    return found


def check_properties(line: str) -> None:
    for name in re.findall(r"(?<![\w-])(?:-P|--project-prop[= ])([\w.]+)", line):
        if not PROPERTIES.fullmatch(name):
            raise Unreadable(f"the property {name} is not known to scripts/gradle_calls.py. Add it there when it brings no library into the build")


def of_a_call(call: str, text: str) -> list[str]:
    """The tasks of a call of Gradle in a workflow. The call is the rest of the line behind the name of the script or the program."""
    try:
        reader = shlex.shlex(call.lstrip("\"'"), posix=True, punctuation_chars=True)
        reader.whitespace_split = True
        reader.commenters = ""
        # A number is the start of a redirection, such as 2>&1.
        words = [word for word in reader if not word.isdigit()]
    except ValueError as error:
        raise Unreadable(f"the command does not end: {error}") from error
    tasks: list[str] = []
    skip = False
    for word in words:
        if skip:
            skip = False
        elif END_OF_COMMAND.fullmatch(word):
            break
        elif word in WITH_A_WORD:
            skip = True
        elif word.startswith("-"):
            if word not in FLAGS and not re.fullmatch(r"--max-workers=\d+|-P.+|-Dorg\.gradle\.jvmargs=.+", word):
                raise Unreadable(f"the option {word} is not known to scripts/gradle_calls.py")
        elif word == REQUESTED:
            tasks += sorted(requested_tasks.TASKS)
        else:
            tasks += of_the_matrix(word, text)
    if not tasks:
        raise Unreadable("the call names no task")
    return tasks


class Scripts:
    """The scripts of the project, with the tasks that each of them runs, itself or through another script. The script that starts Gradle for the
    others gets its tasks from them, and the script that updates the lists gets them from here, so these two are left out."""

    def __init__(self, folder: pathlib.Path):
        self.lines = {path.name: commands(path.read_text(encoding="utf-8"), path.suffix == ".py") for path in sorted(folder.glob("*"))
                      if path.suffix in (".sh", ".py") and not path.name.startswith("test_")
                      and path.name not in ("gradle_with_retry.sh", "update_locked_libraries.sh")}

    def reached(self, name: str) -> list[str]:
        """The script and every script that it starts, itself or through another one."""
        found = [name]
        for script in found:
            for _, line in self.lines[script]:
                found += [other for other in dict.fromkeys(SCRIPT.findall(line)) if other in self.lines and other not in found]
        return found

    def tasks(self, name: str) -> list[str] | None:
        """The tasks that a script names, and None when it does not run Gradle."""
        reached = self.reached(name)
        if not any(STARTS_GRADLE.search(line) for script in reached for _, line in self.lines[script]):
            return None
        found = []
        for script in reached:
            for number, line in self.lines[script]:
                try:
                    check_properties(line)
                    found += with_a_path(line)
                    if word := re.search(r"(?:gradle_with_retry\.sh|\bgradlew)[\"']?(?:\s+--?[\w-]+(?:=\S+)?)*\s+([A-Za-z]\w*)", line):
                        raise Unreadable(f"the task {word.group(1)} needs its path, such as :{word.group(1)}")
                except Unreadable as error:
                    raise Unreadable(f"scripts/{script}:{number}: {error}") from error
        return found


def calls(root: pathlib.Path) -> dict[str, list[str]]:
    """The tasks of every workflow and every shared action that runs Gradle, by the path of the file."""
    scripts = Scripts(root / "scripts")
    found: dict[str, list[str]] = {}
    for path in sorted((root / ".github" / "workflows").glob("*.y*ml")) + sorted((root / ".github" / "actions").glob("*/action.y*ml")):
        text = path.read_text(encoding="utf-8")
        name = str(path.relative_to(root))
        tasks: list[str] = []
        # The scripts that take their tasks from the workflow, with the first line that starts each of them.
        without: dict[str, int] = {}
        for number, line in commands(text):
            line = EXPRESSION.sub(lambda found: "{{" + found.group(1).replace(" ", "") + "}}", line)
            try:
                check_properties(line)
                if re.search(r"codeql-action/autobuild|build-mode:\s*[\"']?autobuild", line):
                    raise Unreadable("the automatic build of CodeQL runs Gradle in a way that is not known here. Name the tasks")
                if re.search(r"\b(?:run|script):\s*>", line):
                    raise Unreadable("a command that is folded over several lines is not read. Start it with a vertical bar")
                for start in STARTS_GRADLE.finditer(line):
                    tasks += of_a_call(line[start.end():], text)
                for script in SCRIPT.findall(line):
                    if script not in scripts.lines or (own := scripts.tasks(script)) is None:
                        continue
                    named = own + [task for word in with_a_path(line) for task in of_the_matrix(word, text)]
                    tasks += named
                    without[script] = 0 if named else without.get(script, number)
            except Unreadable as error:
                raise Unreadable(f"{name}:{number}: {error}") from error
        for script, number in without.items():
            if number:
                raise Unreadable(f"{name}:{number}: scripts/{script} runs Gradle, and neither the script nor the workflow names a task")
        if tasks:
            found[name] = list(dict.fromkeys(tasks))
    return found


def with_another_kotlin(root: pathlib.Path, name: str) -> bool:
    return any(OTHER_KOTLIN in line for _, line in commands((root / name).read_text(encoding="utf-8")))


def main(arguments: list[str], root: pathlib.Path = ROOT) -> int:
    if arguments not in ([], ["--other-kotlin"]):
        print(__doc__, file=sys.stderr)
        return 2
    try:
        found = calls(root)
    except Unreadable as error:
        print(f"{error}.", file=sys.stderr)
        return 1
    print(*dict.fromkeys(task for name, tasks in found.items() if with_another_kotlin(root, name) == bool(arguments) for task in tasks))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
