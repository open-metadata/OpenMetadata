#!/usr/bin/env python3
#  Copyright 2026 Collate
#  Licensed under the Apache License, Version 2.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  http://www.apache.org/licenses/LICENSE-2.0
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.

"""Enforce Java test performance and non-flakiness guardrails against frozen baselines.

Reads the same baseline JSON files used by ServiceTestArchitectureTest and
IntegrationTestArchitectureTest (ADR:2026-12-20-java-test-guardrails-freeze-legacy-debt)
so PRs touching openmetadata-service or openmetadata-integration-tests fail fast without
waiting for a full Maven integration build.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

SERVICE_TEST_ROOT = ROOT / "openmetadata-service/src/test/java"
SERVICE_BASELINE = (
    ROOT
    / "openmetadata-service/src/test/resources/test-guardrails/service-test-baseline.json"
)
IT_TEST_ROOT = ROOT / "openmetadata-integration-tests/src/test/java"
IT_BASELINE = (
    ROOT
    / "openmetadata-integration-tests/src/test/resources/test-guardrails/it-test-baseline.json"
)

EXCLUDED_SERVICE_CLASSES = {
    "org.openmetadata.service.architecture.ServiceTestArchitectureTest",
    "org.openmetadata.service.architecture.TestGuardrailSupport",
    "org.openmetadata.service.architecture.TestGuardrailSupportTest",
}
EXCLUDED_IT_CLASSES = {
    "org.openmetadata.it.architecture.IntegrationTestArchitectureTest",
}

REMEDIATIONS = {
    "no_thread_sleep": (
        "Use deterministic synchronization or Awaitility (pollDelay ZERO via "
        "TestSuiteBootstrap) instead of Thread.sleep / TimeUnit.sleep."
    ),
    "no_global_metrics_registry": (
        "Inject a local SimpleMeterRegistry instead of mutating or reading "
        "Metrics.globalRegistry."
    ),
    "no_mock_static": "Prefer constructor injection or fakes over Mockito.mockStatic.",
    "no_isolated_lock": (
        "Isolate data with TestNamespace or stateless unit fixtures instead of adding "
        "@Isolated, @ResourceLock, or @Execution(SAME_THREAD). An IT that must run alone "
        "carries its TestLane tag; a resource a few ITs share takes a SharedResourceLocks "
        "constant, never another @ResourceLock key."
    ),
    "no_test_ordering": (
        "Each test method must create its own data and run independently without "
        "@TestMethodOrder or @Order."
    ),
    "no_mutable_static_fields": (
        "Use instance fields, TestNamespace, or immutable static final constants "
        "instead of mutable static fields."
    ),
    "no_shared_entities": (
        "Create owned entities inside TestNamespace instead of depending on SharedEntities."
    ),
    "no_new_base_entity_it": (
        "Do not add new BaseEntityIT subclasses (200+ inherited HTTP tests per entity); "
        "write focused API tests instead."
    ),
    "no_it_in_service_package": (
        "Place new integration tests under org.openmetadata.it.., not "
        "org.openmetadata.service.., and test through the public API."
    ),
    "no_service_internals": (
        "Act and assert through the public API (R2). Read your own stored rows through "
        "TestSuiteBootstrap.getJdbi(); count your own requests' statements through "
        "SqlQueryCounter and evict your own entities through ServerCaches (R2a, R2c). A class "
        "that truly needs the server's internals is added to the baseline, which code owners "
        "review."
    ),
    "shared_resource_locks": (
        "A new SharedResourceLocks constant lets more classes block each other. Isolate the "
        "data with TestNamespace instead; if a resource truly cannot be scoped, add its name "
        "to the baseline, which code owners review."
    ),
    "serial_lane": (
        "A SERIAL class runs alone and holds its shard while it does. Isolate its data with "
        "TestNamespace so it runs concurrently; if it truly changes server-wide state, name "
        "that state in its Javadoc and add it to the baseline, which code owners review."
    ),
    "rdf_agent_sparql_requires_isolation": (
        "ITs querying /v1/rdf/sparql/agent read global RdfProjectionStateResolver "
        "readiness, so they run alone: tag the top-level class @Tag(TestLane.RDF) and "
        "@Tag(TestLane.SERIAL)."
    ),
}

TIME_UNITS = "NANOSECONDS|MICROSECONDS|MILLISECONDS|SECONDS|MINUTES|HOURS|DAYS"
RE_SLEEP = re.compile(
    r"\bThread\s*\.\s*sleep\s*\(|\bTimeUnit\s*\.\s*(?:"
    + TIME_UNITS
    + r")\s*\.\s*sleep\s*\("
)
RE_STATIC_IMPORT_SLEEP = re.compile(
    r"^\s*import\s+static\s+java\.lang\.Thread\.(?:sleep|\*)\s*;", re.MULTILINE
)
RE_STATIC_IMPORT_TIME_UNIT = re.compile(
    r"^\s*import\s+static\s+java\.util\.concurrent\.TimeUnit\.(?:(?P<unit>"
    + TIME_UNITS
    + r")|\*)\s*;",
    re.MULTILINE,
)
RE_BARE_SLEEP_CALL = re.compile(r"(?<![.\w])sleep\s*\(")
RE_METRICS_IMPORT = re.compile(
    r"^\s*import\s+(?:static\s+)?io\.micrometer\.core\.instrument\.(?:\*|Metrics(?:\.[*\w]+)?)\s*;",
    re.MULTILINE,
)
RE_METRICS_USAGE = re.compile(
    r"\bio\.micrometer\.core\.instrument\.Metrics\s*\.|\bMetrics\s*\."
)
RE_METRICS_STATIC_IMPORT = re.compile(
    r"^\s*import\s+static\s+io\.micrometer\.core\.instrument\.Metrics\.", re.MULTILINE
)
# Read from the source, not the bytecode: javac copies a constant such as Entity.TABLE into the
# class that uses it, so the compiled class no longer names Entity. Entity's constants are type and
# field names and are allowed; any other import from the server, or a call on Entity, is not.
RE_SERVICE_LINE = re.compile(
    r"^\s*(?:import\s+(?:static\s+)?|package\s+)org\.openmetadata\.service[.;]"
)
RE_ENTITY_CONSTANTS_IMPORT = re.compile(
    r"^\s*import\s+(?:org\.openmetadata\.service\.Entity"
    r"|static\s+org\.openmetadata\.service\.Entity\.[A-Z][A-Z0-9_]*)\s*;"
)
RE_ENTITY_CALL = re.compile(r"\bEntity\s*\.\s*[a-z]\w*\s*\(")
RE_MOCK_STATIC = re.compile(r"\bmockStatic\s*\(")
RE_ISOLATED_LOCK = re.compile(
    r"@(?:org\.junit\.jupiter\.api\.parallel\.)?(?:Isolated|ResourceLock|ResourceLocks)\b"
    r"|@(?:org\.junit\.jupiter\.api\.parallel\.)?Execution\s*\(\s*"
    r"(?:(?:org\.junit\.jupiter\.api\.parallel\.)?ExecutionMode\s*\.\s*)?SAME_THREAD\s*\)"
)
RE_RUNS_ALONE = re.compile(
    r"@(?:org\.junit\.jupiter\.api\.parallel\.)?Isolated\b"
    r"|@(?:org\.junit\.jupiter\.api\.parallel\.)?Execution\s*\(\s*"
    r"(?:(?:org\.junit\.jupiter\.api\.parallel\.)?ExecutionMode\s*\.\s*)?SAME_THREAD\s*\)"
)
RE_RESOURCE_LOCK_KEY = re.compile(
    r"@(?:org\.junit\.jupiter\.api\.parallel\.)?ResourceLock\s*\(\s*(?:value\s*=\s*)?"
    r"(?P<key>[\w.]*)"
)
RE_SHARED_LOCK_KEY = re.compile(r"^(?:[\w.]*\.)?SharedResourceLocks\.(?P<name>\w+)$")
RE_SHARED_LOCK_CONSTANT = re.compile(r"\bstatic\s+final\s+String\s+(\w+)\s*=")
SHARED_LOCKS_FILE = "org/openmetadata/it/util/SharedResourceLocks.java"
RE_LANE_TAG = re.compile(r"@(?:org\.junit\.jupiter\.api\.)?Tag\(\s*TestLane\.([A-Z_]+)\s*\)")
RUNS_ALONE_WITH_RDF = frozenset({"RDF", "SERIAL"})
RE_ORDERING = re.compile(r"@(?:org\.junit\.jupiter\.api\.)?(?:TestMethodOrder|Order)\b")
RE_SHARED_ENTITIES = re.compile(r"\bSharedEntities\b")
# A method that hands out SharedEntities: its callers depend on SharedEntities without naming it.
RE_SHARED_ENTITIES_ACCESSOR = re.compile(r"\bSharedEntities\s+(\w+)\s*\(\s*\)")
RE_CLASS_NAME = re.compile(r"\bclass\s+(\w+)")
RE_GENERIC_ARGS = re.compile(r"<[^<>]*>")
RE_HEADER_EXTENDS = re.compile(r"^\s*extends\s+([\w.]+)")
# Linear-time modifier prefix matcher: leading whitespace sits outside the repeating group,
# and each modifier is followed by horizontal whitespace before the next letter.
RE_STATIC_MODIFIER_LINE = re.compile(
    r"^[ \t]*(?:(?:public|protected|private|static|volatile|transient|final)[ \t]+)+",
    re.MULTILINE,
)
NON_FIELD_KEYWORDS = frozenset(
    {"class", "interface", "enum", "record", "@interface", "void", "synchronized"}
)


def is_service_test_name(stem: str) -> bool:
    """Match Maven Surefire's default runnable test class naming patterns."""
    return stem.startswith("Test") or stem.endswith(("Test", "Tests", "TestCase"))


def is_it_test_name(stem: str) -> bool:
    """Match Maven Failsafe's default runnable integration test naming patterns."""
    return stem.startswith("IT") or stem.endswith(("IT", "ITCase"))


def strip_comments_and_strings(source: str) -> str:
    """Return Java source with comments and string/char literal bodies blanked out."""
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue
        if ch == "/" and nxt == "*":
            i += 2
            while i + 1 < n and not (source[i] == "*" and source[i + 1] == "/"):
                if source[i] == "\n":
                    out.append("\n")
                i += 1
            i += 2
            continue
        if ch == '"' and source[i : i + 3] == '"""':
            out.append('""')
            i += 3
            while i + 2 < n and source[i : i + 3] != '"""':
                if source[i] == "\n":
                    out.append("\n")
                i += 1
            i += 3
            continue
        if ch in ('"', "'"):
            quote = ch
            out.append(quote)
            i += 1
            while i < n and source[i] != quote:
                if source[i] == "\\":
                    i += 2
                    continue
                if source[i] == "\n":
                    out.append("\n")
                i += 1
            if i < n:
                out.append(quote)
                i += 1
            continue
        out.append(ch)
        i += 1
    return "".join(out)


def fqcn_from_path(root: Path, java_file: Path) -> str:
    rel = java_file.relative_to(root).as_posix()
    return rel[: -len(".java")].replace("/", ".")


def has_mutable_static_field(stripped: str) -> bool:
    """Detect class-level non-final static field declarations in linear time."""
    for match in RE_STATIC_MODIFIER_LINE.finditer(stripped):
        modifiers = match.group(0).split()
        if "static" not in modifiers or "final" in modifiers:
            continue
        rest = stripped[match.end() :]
        semi = rest.find(";")
        brace = rest.find("{")
        if semi == -1 or (brace != -1 and brace < semi):
            # Exclude static initializer blocks and method declarations; allow anonymous-class
            # field initializers only when '=' precedes '{'.
            eq = rest.find("=")
            if eq == -1 or (brace != -1 and brace < eq) or semi == -1:
                continue
        declaration = rest[:semi]
        lhs = declaration.split("=", 1)[0].strip()
        if not lhs or "(" in lhs:
            continue
        first_token = lhs.split()[0]
        if first_token in NON_FIELD_KEYWORDS:
            continue
        if re.search(r"[A-Za-z_]\w*$", lhs):
            return True
    return False


def has_sleep(stripped: str) -> bool:
    if RE_SLEEP.search(stripped):
        return True
    if RE_STATIC_IMPORT_SLEEP.search(stripped) and RE_BARE_SLEEP_CALL.search(stripped):
        return True
    imported_units: set[str] = set()
    wildcard_unit = False
    for match in RE_STATIC_IMPORT_TIME_UNIT.finditer(stripped):
        unit = match.group("unit")
        if unit:
            imported_units.add(unit)
        else:
            wildcard_unit = True
    if wildcard_unit:
        return bool(re.search(r"\b(?:" + TIME_UNITS + r")\s*\.\s*sleep\s*\(", stripped))
    if imported_units:
        units_re = "|".join(sorted(imported_units))
        return bool(re.search(r"\b(?:" + units_re + r")\s*\.\s*sleep\s*\(", stripped))
    return False


def has_global_metrics(stripped: str) -> bool:
    if RE_METRICS_STATIC_IMPORT.search(stripped):
        return True
    if RE_METRICS_IMPORT.search(stripped) and RE_METRICS_USAGE.search(stripped):
        return True
    return bool(
        re.search(r"\bio\.micrometer\.core\.instrument\.Metrics\s*\.", stripped)
    )


def uses_service_internals(raw: str) -> bool:
    """Names the server beyond Entity's constants (R2): see RE_SERVICE_LINE."""
    service_lines = [line for line in raw.splitlines() if RE_SERVICE_LINE.match(line)]
    if any(not RE_ENTITY_CONSTANTS_IMPORT.match(line) for line in service_lines):
        return True
    return bool(service_lines) and RE_ENTITY_CALL.search(raw) is not None


def shared_lock_names(it_root: Path) -> frozenset[str]:
    """The constants of SharedResourceLocks: the named resources an IT may lock."""
    path = it_root / SHARED_LOCKS_FILE
    source = path.read_text(encoding="utf-8") if path.is_file() else ""
    return frozenset(RE_SHARED_LOCK_CONSTANT.findall(source))


def has_unnamed_lock(stripped: str, named: frozenset[str]) -> bool:
    """@Isolated, SAME_THREAD, or a @ResourceLock whose key is not a SharedResourceLocks constant.

    A lock on a named shared resource blocks only the classes that share it, so it is allowed.
    """
    if RE_RUNS_ALONE.search(stripped):
        return True
    for match in RE_RESOURCE_LOCK_KEY.finditer(stripped):
        shared = RE_SHARED_LOCK_KEY.match(match.group("key"))
        if not shared or shared.group("name") not in named:
            return True
    return False


def has_top_level_lane_tags(stripped: str, simple_name: str, lanes: frozenset[str]) -> bool:
    """Require the TestLane tags on the owning top-level class header, not on a @Nested class."""
    class_decl = re.search(rf"\bclass\s+{re.escape(simple_name)}\b", stripped)
    if not class_decl:
        return False
    header = stripped[: class_decl.start()]
    return lanes <= set(RE_LANE_TAG.findall(header))


def declared_parents(stripped: str) -> list[tuple[str, str]]:
    """(class, superclass) for each class declared in the source.

    Generic parameters are erased innermost first, so a nested bound such as
    `<T extends EntityInterface<?>, K>` cannot hide the extends clause after it.
    """
    parents: list[tuple[str, str]] = []
    for match in RE_CLASS_NAME.finditer(stripped):
        header = stripped[match.end() : stripped.find("{", match.end())]
        erased = None
        while erased != header:
            erased, header = header, RE_GENERIC_ARGS.sub("", header)
        extends = RE_HEADER_EXTENDS.match(header)
        if extends:
            parents.append((match.group(1), extends.group(1).split(".")[-1]))
    return parents


def shared_entities_accessors(it_root: Path) -> frozenset[str]:
    """Names of the no-argument methods in IT sources that return SharedEntities.

    SharedEntities' own factory methods are left out: callers name the class to reach them.
    """
    names: set[str] = set()
    for java_file in it_root.rglob("*.java"):
        if java_file.stem == "SharedEntities":
            continue
        stripped = strip_comments_and_strings(java_file.read_text(encoding="utf-8"))
        names.update(RE_SHARED_ENTITIES_ACCESSOR.findall(stripped))
    return frozenset(names)


def uses_shared_entities(stripped: str, accessors: frozenset[str]) -> bool:
    """Names SharedEntities, or calls a method that returns it (such as an inherited shared())."""
    if RE_SHARED_ENTITIES.search(stripped):
        return True
    return any(
        re.search(rf"(?:(?<![\w.])|\bthis\.){re.escape(name)}\s*\(\s*\)", stripped)
        for name in accessors
    )


def _class_hierarchy(it_root: Path) -> tuple[dict[str, str], dict[str, set[str]], set[str]]:
    """Each top-level class's superclass, its FQCNs, and the classes tagged TestLane.SERIAL."""
    parent_by_simple: dict[str, str] = {}
    fqcn_by_simple: dict[str, set[str]] = {}
    serial: set[str] = set()
    for java_file in it_root.rglob("*.java"):
        stripped = strip_comments_and_strings(java_file.read_text(encoding="utf-8"))
        simple = java_file.stem
        fqcn_by_simple.setdefault(simple, set()).add(fqcn_from_path(it_root, java_file))
        for cls_name, super_name in declared_parents(stripped):
            if cls_name == simple:
                parent_by_simple[simple] = super_name
        if has_top_level_lane_tags(stripped, simple, frozenset({"SERIAL"})):
            serial.add(simple)
    return parent_by_simple, fqcn_by_simple, serial


def _ancestors(simple: str, parent_by_simple: dict[str, str]) -> list[str]:
    chain: list[str] = []
    curr = parent_by_simple.get(simple)
    while curr and curr not in chain:
        chain.append(curr)
        curr = parent_by_simple.get(curr)
    return chain


def collect_base_entity_subclasses(it_root: Path) -> set[str]:
    """Resolve direct and transitive subclasses of BaseEntityIT across IT sources."""
    parent_by_simple, fqcn_by_simple, _ = _class_hierarchy(it_root)
    return {
        fqcn
        for simple, fqcns in fqcn_by_simple.items()
        if is_it_test_name(simple)
        and simple != "BaseEntityIT"
        and "BaseEntityIT" in _ancestors(simple, parent_by_simple)
        for fqcn in fqcns
    }


def collect_serial_lane_classes(it_root: Path) -> set[str]:
    """IT classes tagged TestLane.SERIAL, or extending one that is (JUnit's @Tag is inherited)."""
    parent_by_simple, fqcn_by_simple, serial = _class_hierarchy(it_root)
    return {
        fqcn
        for simple, fqcns in fqcn_by_simple.items()
        if is_it_test_name(simple)
        and (simple in serial or serial.intersection(_ancestors(simple, parent_by_simple)))
        for fqcn in fqcns
    }


def scan_service_tests(
    service_root: Path, excluded: set[str] | None = None
) -> tuple[dict[str, set[str]], dict[str, Path]]:
    skip = EXCLUDED_SERVICE_CLASSES if excluded is None else excluded
    findings: dict[str, set[str]] = {
        "no_thread_sleep": set(),
        "no_global_metrics_registry": set(),
        "no_mock_static": set(),
        "no_isolated_lock": set(),
        "no_test_ordering": set(),
        "no_mutable_static_fields": set(),
    }
    paths: dict[str, Path] = {}
    if not service_root.is_dir():
        return findings, paths
    for java_file in sorted(service_root.rglob("*.java")):
        if not is_service_test_name(java_file.stem):
            continue
        fqcn = fqcn_from_path(service_root, java_file)
        if fqcn in skip:
            continue
        paths[fqcn] = java_file
        raw = java_file.read_text(encoding="utf-8")
        stripped = strip_comments_and_strings(raw)
        if has_sleep(stripped):
            findings["no_thread_sleep"].add(fqcn)
        if has_global_metrics(stripped):
            findings["no_global_metrics_registry"].add(fqcn)
        if RE_MOCK_STATIC.search(stripped):
            findings["no_mock_static"].add(fqcn)
        if RE_ISOLATED_LOCK.search(stripped):
            findings["no_isolated_lock"].add(fqcn)
        if RE_ORDERING.search(stripped):
            findings["no_test_ordering"].add(fqcn)
        if has_mutable_static_field(stripped):
            findings["no_mutable_static_fields"].add(fqcn)
    return findings, paths


def scan_it_tests(
    it_root: Path, excluded: set[str] | None = None
) -> tuple[dict[str, set[str]], dict[str, Path]]:
    skip = EXCLUDED_IT_CLASSES if excluded is None else excluded
    findings: dict[str, set[str]] = {
        "no_thread_sleep": set(),
        "no_isolated_lock": set(),
        "no_test_ordering": set(),
        "no_mutable_static_fields": set(),
        "no_shared_entities": set(),
        "no_new_base_entity_it": collect_base_entity_subclasses(it_root) - skip,
        "serial_lane": collect_serial_lane_classes(it_root) - skip,
        "no_it_in_service_package": set(),
        "no_service_internals": set(),
        "rdf_agent_sparql_requires_isolation": set(),
    }
    paths: dict[str, Path] = {}
    if not it_root.is_dir():
        return findings, paths
    named_locks = shared_lock_names(it_root)
    findings["shared_resource_locks"] = set(named_locks)
    paths.update({name: it_root / SHARED_LOCKS_FILE for name in named_locks})
    accessors = shared_entities_accessors(it_root)
    for java_file in sorted(it_root.rglob("*.java")):
        if not is_it_test_name(java_file.stem):
            continue
        fqcn = fqcn_from_path(it_root, java_file)
        if fqcn in skip:
            continue
        paths[fqcn] = java_file
        raw = java_file.read_text(encoding="utf-8")
        stripped = strip_comments_and_strings(raw)
        if has_sleep(stripped):
            findings["no_thread_sleep"].add(fqcn)
        if has_unnamed_lock(stripped, named_locks):
            findings["no_isolated_lock"].add(fqcn)
        if RE_ORDERING.search(stripped):
            findings["no_test_ordering"].add(fqcn)
        if has_mutable_static_field(stripped):
            findings["no_mutable_static_fields"].add(fqcn)
        if uses_shared_entities(stripped, accessors):
            findings["no_shared_entities"].add(fqcn)
        if fqcn.startswith("org.openmetadata.service."):
            findings["no_it_in_service_package"].add(fqcn)
        if uses_service_internals(raw):
            findings["no_service_internals"].add(fqcn)
        if '"/v1/rdf/sparql/agent"' in raw and not has_top_level_lane_tags(
            stripped, java_file.stem, RUNS_ALONE_WITH_RDF
        ):
            findings["rdf_agent_sparql_requires_isolation"].add(fqcn)
    return findings, paths


def load_baseline(path: Path) -> dict[str, set[str]]:
    if not path.is_file():
        raise FileNotFoundError(
            f"Missing required test guardrail baseline file: {path}"
        )
    data = json.loads(path.read_text(encoding="utf-8"))
    return {rule: set(entries) for rule, entries in data.get("rules", {}).items()}


def compare_against_baseline(
    findings: dict[str, set[str]],
    baseline: dict[str, set[str]],
    paths: dict[str, Path],
    module_label: str,
    repo_root: Path = ROOT,
) -> list[str]:
    errors: list[str] = []
    emit_annotations = os.environ.get("GITHUB_ACTIONS") == "true"
    for rule, actual in sorted(findings.items()):
        allowed = (
            set()
            if rule == "rdf_agent_sparql_requires_isolation"
            else baseline.get(rule, set())
        )
        added = sorted(actual - allowed)
        # A fixed class left in the baseline would let the violation come back unnoticed.
        errors.extend(
            f"[{module_label}] Rule '{rule}' baseline lists {entry}, which no longer violates "
            "it. Remove it from the baseline."
            for entry in sorted(allowed - actual)
        )
        remediation = REMEDIATIONS.get(rule, "")
        for fqcn in added:
            rel_path = (
                paths[fqcn].relative_to(repo_root).as_posix() if fqcn in paths else fqcn
            )
            message = (
                f"[{module_label}] Rule '{rule}' violated by {fqcn} ({rel_path}). "
                f"{remediation}"
            )
            errors.append(message)
            if emit_annotations and fqcn in paths:
                print(f"::error file={rel_path}::{message}")
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--module",
        choices=("all", "service", "it"),
        default="all",
        help="Which test module to validate (default: all).",
    )
    args = parser.parse_args(argv)

    errors: list[str] = []
    if args.module in ("all", "service"):
        svc_findings, svc_paths = scan_service_tests(SERVICE_TEST_ROOT)
        svc_baseline = load_baseline(SERVICE_BASELINE)
        errors.extend(
            compare_against_baseline(
                svc_findings, svc_baseline, svc_paths, "openmetadata-service"
            )
        )
    if args.module in ("all", "it"):
        it_findings, it_paths = scan_it_tests(IT_TEST_ROOT)
        it_baseline = load_baseline(IT_BASELINE)
        errors.extend(
            compare_against_baseline(
                it_findings, it_baseline, it_paths, "openmetadata-integration-tests"
            )
        )

    if errors:
        print(
            f"Java test guardrails failed with {len(errors)} new violation(s) or stale entries:",
            file=sys.stderr,
        )
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary_path:
            lines = [
                "### Java Test Guardrails Failed",
                "",
                f"Found **{len(errors)}** new test guardrail violation(s) or stale baseline entries:",
                "",
                *[f"- {err}" for err in errors],
                "",
            ]
            with Path(summary_path).open("a", encoding="utf-8") as handle:
                handle.write("\n".join(lines))
        return 1

    print("Java test guardrails clean (0 new violations, 0 stale entries).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
