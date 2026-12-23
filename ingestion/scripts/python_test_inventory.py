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
"""Map each ingestion test file to the import layer it tests and count weak assertions.

A test's owner is the package in the highest `.importlinter` layer it imports, since tests
import lower layers (generated models, utils) only as fixtures. Its expected directory mirrors
that package under the suite root, so `metadata.profiler` tests belong in `unit/profiler/`.
Connector adapters own at connector level (`ingestion.source.database.mysql`), and shared
connector modules at connector-type level (`ingestion.source.database`).
"""

import argparse
import ast
import configparser
import csv
import json
import sys
import warnings
from collections import Counter
from collections.abc import Sequence
from pathlib import Path

SUITES = ("unit", "integration")
CONNECTORS = "ingestion.source"
STATUSES = ("placed", "misplaced", "ambiguous", "unclassified")
SMELLS = ("no_assertion", "mock_only", "weak_only", "heavy_mock")
FIELDS = ("path", "owner", "layer", "also", "expected_dir", "status", "tests", *SMELLS)

MOCK_ASSERTS = frozenset(
    {
        "assert_called",
        "assert_called_once",
        "assert_called_with",
        "assert_called_once_with",
        "assert_any_call",
        "assert_has_calls",
        "assert_not_called",
        "assert_awaited",
        "assert_awaited_once",
        "assert_awaited_with",
        "assert_awaited_once_with",
        "assert_any_await",
        "assert_has_awaits",
        "assert_not_awaited",
    }
)
WEAK_UNITTEST_ASSERTS = frozenset({"assertIsNotNone", "assertIsInstance"})
EXPRESSION_ASSERTS = frozenset({"assertTrue", "assertFalse"})
DELEGATED_PREFIXES = ("assert", "_assert", "check", "_check", "verify", "_verify")
HEAVY_MOCK_TARGETS = 3
# A conftest's imports reach every test in its directory tree, so it imports only the connectors
# whose test directories contain it. Each exception names why it cannot move.
CONFTESTS_IMPORTING_OTHER_CONNECTORS = {
    "integration/auto_classification/containers/conftest.py": (
        "the auto-classification suite has mixed owners and stays whole; it writes the storage "
        "connector's manifest template to drive container ingestion"
    ),
}


def parse(path: Path) -> ast.Module:
    """Parse a source file without echoing its own SyntaxWarnings (invalid escapes in test strings)."""
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", SyntaxWarning)
        return ast.parse(path.read_text(), filename=str(path))


def load_layers(root: Path) -> dict[str, int]:
    """Return each layered package tail with its rank, 0 being the highest layer."""
    parser = configparser.ConfigParser()
    parser.read(root / ".importlinter")
    lines = parser["importlinter:contract:layers"]["layers"].splitlines()
    tails = [[tail.strip() for tail in line.split(":") if tail.strip()] for line in lines if line.strip()]
    return {tail: rank for rank, group in enumerate(tails) for tail in group}


def owning_package(module: str, layers: dict[str, int], sources: list[Path]) -> tuple[int, str, str] | None:
    """Return (rank, layer tail, owning package) for a `metadata.*` module, or None if unlayered."""
    parts = module.split(".")
    match = None
    if parts[0] == "metadata":
        for end in range(len(parts), 1, -1):
            tail = ".".join(parts[1:end])
            if tail in layers:
                package = tail
                if tail == CONNECTORS:
                    package = _connector_package(parts[end:], sources)
                match = (layers[tail], tail, package)
                break
    return match


def _connector_package(rest: list[str], sources: list[Path]) -> str:
    roots = [source / CONNECTORS.replace(".", "/") for source in sources]
    depth = next((n for n in (2, 1) if len(rest) >= n and any(root.joinpath(*rest[:n]).is_dir() for root in roots)), 0)
    return ".".join([CONNECTORS, *rest[:depth]])


def imported_modules(tree: ast.AST) -> set[str]:
    modules = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            modules.update(alias.name for alias in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module and node.level == 0:
            modules.add(node.module)
    return modules


def choose_owner(candidates: set[tuple[int, str, str]], relative: str) -> tuple[list[str], dict[str, str]]:
    """Return the most specific packages of the highest layer the test imports, and their layer tails.

    Connector tests drive their connector through the top layer (workflow, cli, sdk, ...), so that
    layer does not own a test that also names a connector, unless the test already sits in the
    entrypoint's directory.
    """
    connector_rank = next((rank for rank, tail, _ in candidates if tail == CONNECTORS), None)
    if connector_rank is not None and not any(
        _contains(package, relative) for rank, _, package in candidates if rank == 0
    ):
        candidates = {candidate for candidate in candidates if candidate[0] >= connector_rank}
    owners: list[str] = []
    tails: dict[str, str] = {}
    if candidates:
        top = min(rank for rank, _, _ in candidates)
        tails = {package: tail for rank, tail, package in candidates if rank == top}
        owners = sorted(p for p in tails if not any(other.startswith(p + ".") for other in tails))
    return owners, tails


def _contains(package: str, relative: str) -> bool:
    suite = relative.split("/", 1)[0]
    return relative.startswith(f"{suite}/{package.replace('.', '/')}/")


def _layer_named_by_directory(directories: list[str], layers: dict[str, int]) -> tuple[int, str, str] | None:
    """Return the layer package that the outermost directories below the suite name, if any.

    Either the full package path (`ingestion/ometa`) or its last part (`ometa`) counts, read from the
    suite root or from the legacy `metadata/` mirror; a nested `source/` or `api/` directory does not.
    """
    if directories[:1] == ["metadata"]:
        directories = directories[1:]
    named = [
        tail
        for tail in layers
        if directories[: tail.count(".") + 1] == tail.split(".") or directories[:1] == [tail.rsplit(".", 1)[-1]]
    ]
    tail = max(named, key=len, default=None)
    return (layers[tail], tail, tail) if tail else None


def connector_names(sources: list[Path]) -> dict[str, str]:
    """Map each connector directory name, unique across connector types, to its package."""
    return {
        path.name: f"{CONNECTORS}.{path.parent.name}.{path.name}"
        for source in sources
        for path in (source / CONNECTORS.replace(".", "/")).glob("*/*")
        if path.is_dir() and not path.name.startswith("_")
    }


def classify_test(function: ast.AST) -> set[str]:
    """Return the assertion smells of one test function."""
    strong = weak = mock = False
    patch_targets = 0
    for node in ast.walk(function):
        if isinstance(node, ast.Assert):
            if _is_weak_assert(node.test):
                weak = True
            else:
                strong = True
        elif isinstance(node, ast.Call):
            name = _call_name(node)
            if name in MOCK_ASSERTS:
                mock = True
            elif name in WEAK_UNITTEST_ASSERTS or (
                name in EXPRESSION_ASSERTS and node.args and _is_weak_assert(node.args[0])
            ):
                weak = True
            elif name in EXPRESSION_ASSERTS:
                strong = True
            elif name in ("raises", "warns") or name.startswith(DELEGATED_PREFIXES):
                strong = True
            elif name == "patch" and _first_arg_is_internal_target(node):
                patch_targets += 1
    smells = set()
    if not (strong or weak or mock):
        smells.add("no_assertion")
    if mock and not (strong or weak):
        smells.add("mock_only")
    if weak and not (strong or mock):
        smells.add("weak_only")
    if patch_targets >= HEAVY_MOCK_TARGETS:
        smells.add("heavy_mock")
    return smells


def _is_weak_assert(test: ast.expr) -> bool:
    """Truthiness of a bare value, `is not None` and `isinstance` check that something exists, not what it is."""
    if isinstance(test, ast.UnaryOp) and isinstance(test.op, ast.Not):
        test = test.operand
    is_not_none = (
        isinstance(test, ast.Compare)
        and len(test.ops) == 1
        and isinstance(test.ops[0], ast.IsNot)
        and isinstance(test.comparators[0], ast.Constant)
        and test.comparators[0].value is None
    )
    truthy = isinstance(test, (ast.Name, ast.Attribute))
    is_instance = isinstance(test, ast.Call) and _call_name(test) == "isinstance"
    return is_not_none or truthy or is_instance


def _call_name(call: ast.Call) -> str:
    func = call.func
    name = ""
    if isinstance(func, ast.Name):
        name = func.id
    elif isinstance(func, ast.Attribute):
        name = func.attr
    return name


def _first_arg_is_internal_target(call: ast.Call) -> bool:
    first = call.args[0] if call.args else None
    return isinstance(first, ast.Constant) and isinstance(first.value, str) and first.value.startswith("metadata.")


def collect_test_functions(tree: ast.Module) -> list[ast.AST]:
    """The functions pytest collects: module-level `test*` functions and `test*` methods of `Test*` classes
    or `TestCase` subclasses, never fixtures."""

    def is_test(node: ast.AST) -> bool:
        return (
            isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
            and node.name.startswith("test")
            and not any("fixture" in ast.unparse(decorator) for decorator in node.decorator_list)
        )

    def is_test_class(node: ast.ClassDef) -> bool:
        return node.name.startswith("Test") or any(ast.unparse(base).endswith("TestCase") for base in node.bases)

    functions = []
    for node in tree.body:
        if is_test(node):
            functions.append(node)
        elif isinstance(node, ast.ClassDef) and is_test_class(node):
            functions.extend(item for item in node.body if is_test(item))
    return functions


def describe(
    path: Path, tests_root: Path, layers: dict[str, int], sources: list[Path], connectors: dict[str, str]
) -> dict:
    relative = path.relative_to(tests_root).as_posix()
    tree = parse(path)
    candidates = {match for module in imported_modules(tree) if (match := owning_package(module, layers, sources))}
    directories = relative.split("/")[:-1]
    named = next((connectors[part] for part in directories if part in connectors), None)
    if named and not any(tail == CONNECTORS and package != CONNECTORS for _, tail, package in candidates):
        candidates.add((layers[CONNECTORS], CONNECTORS, named))
    # A test that gets its client from a fixture imports only models; its directory is the better signal.
    hint = _layer_named_by_directory(directories[1:], layers)
    if hint and (not candidates or hint[0] < min(rank for rank, _, _ in candidates)):
        candidates.add(hint)
    # A test already filed under a package it imports stays with that package.
    if hint and hint[1] != CONNECTORS and any(tail == hint[1] for _, tail, _ in candidates):
        candidates = {candidate for candidate in candidates if candidate[0] >= hint[0]}
    # Root modules of ingestion.source (sqa_types, models, connections) are fixtures for other layers.
    if any(package != CONNECTORS and rank < max(layers.values()) for rank, _, package in candidates):
        candidates = {candidate for candidate in candidates if candidate[2] != CONNECTORS}
    owners, tails = choose_owner(candidates, relative)
    placed = [owner for owner in owners if _contains(owner, relative)]
    if not owners:
        status, owner = "unclassified", ""
    elif placed:
        status, owner = "placed", placed[-1]
    elif len(owners) == 1:
        status, owner = "misplaced", owners[0]
    else:
        status, owner = "ambiguous", " ".join(owners)
    suite = relative.split("/", 1)[0]
    functions = collect_test_functions(tree)
    smells = Counter(smell for function in functions for smell in classify_test(function))
    return {
        "path": relative,
        "owner": owner,
        "layer": " ".join(sorted({tails[o] for o in owner.split()})) if owner else "",
        "also": " ".join(o for o in owners if o != owner and status == "placed"),
        "expected_dir": f"{suite}/{owner.replace('.', '/')}" if status in ("placed", "misplaced") else "",
        "status": status,
        "tests": len(functions),
        **{smell: smells[smell] for smell in SMELLS},
    }


def inventory(root: Path, tests_root: Path | None = None, sources: Sequence[Path] = ()) -> list[dict]:
    """Describe every unit and integration test file, classified by `root`'s layer contract.

    `tests_root` and `sources` describe an edition that overlays the `metadata` namespace,
    such as a downstream distribution; `root/src/metadata` is always one of the sources.
    """
    layers = load_layers(root)
    sources = [root / "src/metadata", *sources]
    tests_root = tests_root or root / "tests"
    connectors = connector_names(sources)
    paths = sorted(
        path
        for suite in SUITES
        for pattern in ("test_*.py", "*_test.py")
        for path in (tests_root / suite).rglob(pattern)
    )
    return [describe(path, tests_root, layers, sources, connectors) for path in paths]


def conftests_importing_other_connectors(
    root: Path, tests_root: Path | None = None, sources: Sequence[Path] = ()
) -> list[str]:
    """Each conftest.py that imports a connector outside whose test directory it sits."""
    layers = load_layers(root)
    sources = [root / "src/metadata", *sources]
    tests_root = tests_root or root / "tests"
    found = set()
    for suite in SUITES:
        for path in (tests_root / suite).rglob("conftest.py"):
            relative = path.relative_to(tests_root).as_posix()
            for module in imported_modules(parse(path)):
                match = owning_package(module, layers, sources)
                if (
                    match
                    and match[1] == CONNECTORS
                    and not _contains(match[2], relative)
                    and relative not in CONFTESTS_IMPORTING_OTHER_CONNECTORS
                ):
                    found.add(f"{relative}: imports {match[2]}")
    return sorted(found)


def summarize(rows: list[dict]) -> str:
    statuses = Counter(row["status"] for row in rows)
    lines = ["## Placement", "", "| status | files |", "| --- | --- |"]
    lines += [f"| {status} | {statuses[status]} |" for status in STATUSES]
    lines += [
        "",
        "## By owning layer",
        "",
        "| layer | files | placed | misplaced | ambiguous |",
        "| --- | --- | --- | --- | --- |",
    ]
    by_layer: dict[str, Counter] = {}
    for row in rows:
        if row["layer"]:
            by_layer.setdefault(row["layer"], Counter())[row["status"]] += 1
    for layer, counts in sorted(by_layer.items()):
        total = sum(counts.values())
        lines.append(f"| {layer} | {total} | {counts['placed']} | {counts['misplaced']} | {counts['ambiguous']} |")
    lines += ["", "## Assertion smells", "", "| smell | tests | files |", "| --- | --- | --- |"]
    for smell in SMELLS:
        tests = sum(row[smell] for row in rows)
        files = sum(1 for row in rows if row[smell])
        lines.append(f"| {smell} | {tests} | {files} |")
    lines.append(f"\n{len(rows)} files, {sum(row['tests'] for row in rows)} test functions.")
    return "\n".join(lines) + "\n"


def smell_counts(rows: list[dict]) -> dict[str, dict[str, int]]:
    return {
        row["path"]: {smell: row[smell] for smell in SMELLS if row[smell]}
        for row in rows
        if any(row[s] for s in SMELLS)
    }


def check_smells(rows: list[dict], baseline: dict[str, dict[str, int]]) -> list[str]:
    """Return one line per file whose count of some smell grew past its baseline (absent files count 0)."""
    return [
        f"{path}: {smell} {baseline.get(path, {}).get(smell, 0)} -> {count}"
        for path, counts in sorted(smell_counts(rows).items())
        for smell, count in counts.items()
        if count > baseline.get(path, {}).get(smell, 0)
    ]


def check_totals(rows: list[dict], base: dict[str, dict[str, int]]) -> list[str]:
    """Return one line per smell whose total grew past the base's; totals survive moving a test."""
    current = smell_counts(rows)
    return [
        f"{smell} total {before} -> {after}"
        for smell in SMELLS
        if (after := sum(c.get(smell, 0) for c in current.values()))
        > (before := sum(c.get(smell, 0) for c in base.values()))
    ]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1], help="ingestion directory")
    parser.add_argument("--tests", type=Path, help="test directory of an overlay edition (default: ROOT/tests)")
    parser.add_argument("--source", type=Path, action="append", default=[], help="overlay `metadata` source tree")
    parser.add_argument("--csv", type=Path, help="write one row per test file here")
    parser.add_argument("--write-baseline", type=Path, help="record each file's assertion-smell counts here")
    parser.add_argument("--check", type=Path, help="fail when a file has more assertion smells than this baseline")
    parser.add_argument(
        "--check-total", type=Path, help="also fail when a smell's total exceeds this baseline (the base branch's)"
    )
    args = parser.parse_args()
    rows = inventory(args.root, tests_root=args.tests, sources=args.source)
    if args.csv:
        with args.csv.open("w", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=FIELDS)
            writer.writeheader()
            writer.writerows(rows)
    if args.write_baseline:
        args.write_baseline.write_text(json.dumps(smell_counts(rows), indent=1, sort_keys=True) + "\n")
    if args.check:
        grown = check_smells(rows, json.loads(args.check.read_text()))
        if args.check_total:
            grown += check_totals(rows, json.loads(args.check_total.read_text()))
        foreign = conftests_importing_other_connectors(args.root, tests_root=args.tests, sources=args.source)
        sys.stdout.write("".join(f"{line}\n" for line in [*grown, *foreign]))
        if grown:
            sys.stdout.write(
                "Assertion smells grew: assert observable outcomes, then rerun; to accept, rerun with "
                f"--write-baseline {args.check}\n"
            )
        if foreign:
            sys.stdout.write(
                "A conftest.py reaches every test below it: move the connector import into that connector's "
                "test directory, or record why it cannot move in CONFTESTS_IMPORTING_OTHER_CONNECTORS\n"
            )
        if grown or foreign:
            sys.exit(1)
    else:
        sys.stdout.write(summarize(rows))


if __name__ == "__main__":
    main()
