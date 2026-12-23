#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""Select the ingestion unit and integration tests a change can break.

Layers come from `ingestion/.importlinter`; test ownership from `python_test_inventory.py`.
A connector change runs that connector's tests, the tests of connectors that import it, and the
entrypoint tests. A framework change runs every test owned by its layer or a higher one, since
siblings in a layer may import each other. Any test whose imports reach a changed module runs too.
Primitives, generated models, anything a lower layer imports upward, test setup, shared test data,
build inputs, the selector itself, unrecognised paths, and a Python change that selects nothing run
everything. Selection only adds tests; the nightly full run backs up what it cannot see, such as
connectors loaded by name at runtime.
"""

import argparse
import ast
import configparser
import functools
import subprocess
import sys
from dataclasses import dataclass, field
from pathlib import Path

if __package__ in (None, ""):
    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))

from ingestion.scripts.python_test_inventory import (
    CONNECTORS,
    imported_modules,
    inventory,
    load_layers,
    owning_package,
    parse,
)

SUITES = ("unit", "integration")
SUITE_SETUP = ("conftest.py", "integration_base.py", "containers.py", "__init__.py")
RUN_ALL_PATHS = {
    "ingestion/pyproject.toml": "build",
    "ingestion/setup.py": "build",
    "ingestion/uv.lock": "build",
    "ingestion/noxfile.py": "build",
    "ingestion/Makefile": "build",
    "ingestion/.importlinter": "selector",
    "ingestion/scripts/select_python_tests.py": "selector",
    "ingestion/scripts/python_test_inventory.py": "selector",
}
RUN_ALL_PREFIXES = {
    "openmetadata-spec/": "build",
    "ingestion/src/_openmetadata_testutils/": "suite setup",
    "ingestion/tests/conftest.py": "suite setup",
    "ingestion/tests/utils/": "suite setup",
}
# lint-imports checks every module, so a selected subset must still run it.
ALWAYS_RUN_TESTS = {"unit/test_import_layers.py": "layer contract check runs on every Python change"}
UNRELATED_PREFIXES = (
    "openmetadata-ui/",
    "openmetadata-ui-core-components/",
    "openmetadata-service/",
    "openmetadata-integration-tests/",
    "openmetadata-java-client/",
    "openmetadata-sdk/",
    "openmetadata-mcp/",
    "openmetadata-k8s-operator/",
    "openmetadata-dist/",
    "openmetadata-clients/",
    "openmetadata-shaded-deps/",
    "common/",
    "bootstrap/",
    "conf/",
    "docs/",
    "ingestion/tests/cli_e2e/",
    "ingestion/tests/cli_e2e_v2/",
    "ingestion/tests/load/",
    "ingestion/tests/tooling/",
)


@dataclass
class Selection:
    everything: bool = False
    reasons: list[str] = field(default_factory=list)
    tests: dict[str, str] = field(default_factory=dict)

    def run_all(self, reason: str) -> None:
        self.everything = True
        self.reasons.append(reason)

    def add_always_run(self, tests_root: Path) -> None:
        for test, reason in ALWAYS_RUN_TESTS.items():
            if (tests_root / test).is_file():
                self.tests.setdefault(test, reason)


def changed_files(repo: Path, base: str) -> list[str]:
    def git(*args: str) -> list[str]:
        out = subprocess.run(["git", *args], cwd=repo, check=True, capture_output=True, text=True).stdout
        return [line for line in out.splitlines() if line]

    merge_base = git("merge-base", base, "HEAD")[0]
    # --no-renames: a moved module also reports the path it left, which its importers still name
    changed = git("diff", "--name-only", "--no-renames", merge_base)
    return sorted(set(changed) | set(git("ls-files", "--others", "--exclude-standard")))


def upward_targets(root: Path) -> set[str]:
    parser = configparser.ConfigParser()
    parser.read(root / ".importlinter")
    lines = parser["importlinter:contract:layers"].get("ignore_imports", "").splitlines()
    return {line.split("->")[1].strip() for line in lines if "->" in line}


def connector_importers(sources: list[Path], layers: dict[str, int]) -> dict[str, set[str]]:
    """Map each connector package to the connector packages that import it."""
    importers: dict[str, set[str]] = {}
    for source in sources:
        root = source / CONNECTORS.replace(".", "/")
        for path in root.rglob("*.py"):
            importer = owning_package(module_of(path, source.parent), layers, sources)
            if not importer:
                continue
            for module in imported_modules(parse(path)):
                match = owning_package(module, layers, sources)
                if match and match[1] == CONNECTORS and match[2] != importer[2]:
                    importers.setdefault(match[2], set()).add(importer[2])
    return importers


class ImportGraph:
    """Module-level imports of `metadata.*` sources and `ingestion.tests.*` test modules."""

    def __init__(self, repo: Path):
        self.files: dict[str, Path] = {}
        for base in (repo / "ingestion/src", repo):
            roots = [base / "metadata"] if base.name == "src" else [repo / "ingestion/tests"]
            for root in roots:
                for path in root.rglob("*.py"):
                    if "__pycache__" not in path.parts:
                        self.files[module_of(path, base)] = path
        self.importers: dict[str, set[str]] = {}
        for module, path in self.files.items():
            for imported in self.imports_of(module, path):
                self.importers.setdefault(imported, set()).add(module)

    def imports_of(self, module: str, path: Path) -> set[str]:
        package = module if path.name == "__init__.py" else module.rpartition(".")[0]
        found: set[str] = set()
        for node in ast.walk(parse(path)):
            names: list[str] = []
            if isinstance(node, ast.Import):
                names = [alias.name for alias in node.names]
            elif isinstance(node, ast.ImportFrom):
                base = node.module or ""
                if node.level:
                    anchor = package.split(".")[: len(package.split(".")) - node.level + 1]
                    base = ".".join([*anchor, base] if base else anchor)
                names = [base, *(f"{base}.{alias.name}" for alias in node.names)]
            elif isinstance(node, ast.Constant) and isinstance(node.value, str):
                # import_module("metadata...") and patch("metadata...") name a module the code depends on
                names = [node.value] if node.value.startswith("metadata.") and " " not in node.value else []
            for name in names:
                if name.startswith(("metadata", "ingestion.tests")):
                    parts = name.split(".")
                    found.update(".".join(parts[:i]) for i in range(1, len(parts) + 1))
        # Names of deleted modules stay, so a deletion still reaches the files that import it.
        return found

    def affected(self, modules: set[str]) -> set[str]:
        """The modules and every module that imports one of them, transitively."""
        seen = set(modules)
        frontier = list(modules)
        while frontier:
            for importer in self.importers.get(frontier.pop(), ()):
                if importer not in seen:
                    seen.add(importer)
                    frontier.append(importer)
        return seen


def module_of(path: Path, src: Path) -> str:
    rel = path.relative_to(src)
    parts = list(rel.with_suffix("").parts) if path.suffix == ".py" else list(rel.parent.parts)
    if parts and parts[-1] == "__init__":
        parts = parts[:-1]
    return ".".join(parts)


def scope_conftests(test: Path, tests_root: Path) -> list[Path]:
    """The conftest.py files pytest loads for a test, from its directory up to its suite root."""
    suite_root = tests_root / test.relative_to(tests_root).parts[0]
    directories = [test.parent, *test.parent.parents]
    scope = directories[: directories.index(suite_root) + 1]
    return [directory / "conftest.py" for directory in scope if (directory / "conftest.py").is_file()]


@functools.lru_cache(maxsize=1024)
def modules_imported_by(path: Path) -> frozenset[str]:
    return frozenset(imported_modules(parse(path)))


def packages_of_test(
    path: Path, row: dict, layers: dict[str, int], sources: list[Path], conftests: list[Path]
) -> set[str]:
    packages = set(row["owner"].split()) | set(row["also"].split())
    for source in (path, *conftests):
        for module in modules_imported_by(source):
            match = owning_package(module, layers, sources)
            if match:
                packages.add(match[2])
    return packages


@dataclass
class Changes:
    tests: set[str] = field(default_factory=set)
    helper_dirs: set[str] = field(default_factory=set)
    connectors: set[str] = field(default_factory=set)
    framework_rank: int | None = None
    framework_packages: set[str] = field(default_factory=set)
    modules: set[str] = field(default_factory=set)
    relevant: bool = False


def classify(path: str, repo: Path, layers: dict[str, int], upward: set[str]) -> tuple[str, str]:
    """Return (kind, detail) for one changed repository path."""
    root = repo / "ingestion"
    reason = RUN_ALL_PATHS.get(path) or next(
        (why for prefix, why in RUN_ALL_PREFIXES.items() if path.startswith(prefix)), None
    )
    kind: tuple[str, str]
    if reason:
        kind = ("all", f"{reason} change")
    elif path.startswith(UNRELATED_PREFIXES) or (path.endswith(".md") and not path.startswith("ingestion/src/")):
        kind = ("skip", "")
    elif path.startswith("ingestion/tests/"):
        kind = classify_test_path(path.removeprefix("ingestion/tests/"), root / "tests")
    elif path.startswith("ingestion/src/metadata/"):
        module = module_of(repo / path, root / "src")
        match = owning_package(module, layers, [root / "src/metadata"])
        if match is None:
            kind = ("all", "unlayered module")
        elif any(module == target or (target != "metadata" and module.startswith(target + ".")) for target in upward):
            kind = ("all", "imported upward by a lower layer (.importlinter ignore_imports)")
        elif match[0] >= layers["utils"]:
            kind = ("all", f"{'generated' if match[1] == 'generated' else 'primitives'} change")
        elif match[1] == CONNECTORS:
            kind = ("connector", match[2])
        else:
            kind = ("framework", match[2])
    else:
        kind = ("all", "unrecognised path")
    return kind


def classify_test_path(rel: str, tests_root: Path) -> tuple[str, str]:
    suite = rel.split("/", 1)[0]
    name = Path(rel).name
    directory = tests_root / Path(rel).parent
    if suite not in SUITES:
        kind = ("all", "unrecognised test path")
    elif Path(rel).parent == Path(suite) and name in SUITE_SETUP:
        kind = ("all", f"{suite} suite setup change")
    elif name.startswith("test_") and name.endswith(".py"):
        # A deleted test still matters: its importers run, or everything does when none do.
        kind = ("test", rel) if (tests_root / rel).exists() else ("deleted", rel)
    elif name.endswith(".py") or any(directory.glob("test_*.py")):
        kind = ("helper", Path(rel).parent.as_posix())
    else:
        # data read by tests elsewhere (tests/unit/resources/...): the readers are not visible statically
        kind = ("all", "shared test data change")
    return kind


def with_importers(connectors: set[str], importers: dict[str, set[str]]) -> set[str]:
    """Add every connector that imports an affected connector, transitively."""
    affected = set(connectors)
    frontier = list(connectors)
    while frontier:
        package = frontier.pop()
        for key, dependents in importers.items():
            if key == package or key.startswith(package + "."):
                for dependent in dependents - affected:
                    affected.add(dependent)
                    frontier.append(dependent)
    return affected


def reason_for_test(
    row: dict, packages: set[str], owner_rank: int | None, changes: Changes, connector_rank: int
) -> str | None:
    rel = row["path"]
    reasons = [
        (rel in changes.tests, "changed"),
        (any(rel.startswith(d + "/") for d in changes.helper_dirs), "test helper changed"),
        (
            any(p == c or p.startswith(c + ".") for p in packages for c in changes.connectors),
            "imports an affected connector",
        ),
        (bool(changes.connectors) and owner_rank is not None and owner_rank < connector_rank, "entrypoint test"),
        (
            changes.framework_rank is not None and owner_rank is not None and owner_rank <= changes.framework_rank,
            "owned by the changed layer or a higher one",
        ),
        (bool(packages & changes.framework_packages), "imports a changed package"),
    ]
    return next((why for matched, why in reasons if matched), None)


def reason_to_run(
    row: dict, repo: Path, reached: set[str], changes: Changes, layers: dict[str, int], sources: list[Path]
) -> str | None:
    tests_root = repo / "ingestion/tests"
    test = tests_root / row["path"]
    conftests = scope_conftests(test, tests_root)
    if row["path"] not in changes.tests:
        if module_of(test, repo) in reached:
            return "imports a changed module"
        if any(module_of(conftest, repo) in reached for conftest in conftests):
            return "its conftest imports a changed module"
    packages = packages_of_test(test, row, layers, sources, conftests)
    ranks = [owning_package(f"metadata.{p}", layers, sources)[0] for p in row["owner"].split()]
    return reason_for_test(row, packages, min(ranks) if ranks else None, changes, layers[CONNECTORS])


def select(repo: Path, changed: list[str] | None = None, base: str | None = None) -> Selection:
    """Return the tests (paths relative to ingestion/tests) the changed files can break."""
    root = repo / "ingestion"
    sources = [root / "src/metadata"]
    changed = changed if changed is not None else changed_files(repo, base or "origin/main")
    layers = load_layers(root)
    upward = upward_targets(root)
    selection = Selection()
    changes = Changes()
    python_changed = False
    for path in changed:
        kind, detail = classify(path, repo, layers, upward)
        changes.relevant |= kind != "skip"
        python_changed |= kind != "skip" and path.endswith(".py")
        if path.endswith(".py") and path.startswith(("ingestion/src/metadata/", "ingestion/tests/")):
            changes.modules.add(
                module_of(repo / path, repo / "ingestion/src") if "/src/" in path else module_of(repo / path, repo)
            )
        elif path.startswith("ingestion/src/metadata/"):
            changes.modules.add(module_of(repo / path, repo / "ingestion/src"))
        if kind == "all":
            selection.run_all(f"{path}: {detail}")
        elif kind == "test":
            changes.tests.add(detail)
        elif kind == "helper":
            changes.helper_dirs.add(detail)
        elif kind == "connector":
            changes.connectors.add(detail)
        elif kind == "framework":
            rank = owning_package(f"metadata.{detail}", layers, sources)[0]
            changes.framework_rank = rank if changes.framework_rank is None else max(changes.framework_rank, rank)
            changes.framework_packages.add(detail)
    if not selection.everything:
        changes.connectors = with_importers(changes.connectors, connector_importers(sources, layers))
        reached = ImportGraph(repo).affected(changes.modules)
        for row in inventory(root):
            reason = reason_to_run(row, repo, reached, changes, layers, sources)
            if reason:
                selection.tests[row["path"]] = reason
        if not selection.tests and changes.relevant:
            selection.run_all("no test selected for a Python change; running everything rather than nothing")
        elif python_changed:
            selection.add_always_run(root / "tests")
    return selection


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--repo", type=Path, default=Path(__file__).resolve().parents[2])
    changes = parser.add_mutually_exclusive_group()
    changes.add_argument("--base", default="origin/main", help="diff from the merge base with this ref")
    changes.add_argument("--changed", nargs="+", help="repository-relative changed paths")
    parser.add_argument("--suite", choices=SUITES, help="print pytest paths for one suite, or ALL")
    args = parser.parse_args()
    selection = select(args.repo, changed=args.changed, base=args.base)
    if args.suite:
        paths = sorted(f"tests/{rel}" for rel in selection.tests if rel.startswith(args.suite + "/"))
        sys.stdout.write("ALL\n" if selection.everything else "".join(f"{p}\n" for p in paths))
    elif selection.everything:
        sys.stdout.write("Run everything:\n" + "".join(f"  {r}\n" for r in selection.reasons))
    else:
        for suite in SUITES:
            chosen = sorted(rel for rel in selection.tests if rel.startswith(suite + "/"))
            sys.stdout.write(f"{suite}: {len(chosen)} test files\n")
            sys.stdout.write("".join(f"  tests/{rel}  ({selection.tests[rel]})\n" for rel in chosen))


if __name__ == "__main__":
    main()
