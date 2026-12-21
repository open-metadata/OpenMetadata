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

"""Partition OpenMetadata Java integration tests into time-balanced CI shards.

Reads lane membership properties from openmetadata-integration-tests/pom.xml,
scans concrete *IT.java and *Test.java classes under the IT source root, and
packs them against measured per-class durations (.github/java-tests/it-timings.json,
or the fresher copy the nightly keeps on the ci/java-it-timing branch) with zero
skipped or duplicated classes.

The run's runners (at most max_run_shards) go to the pools so the slowest shard ends as
early as possible: each next shard goes to the bottleneck pool, so the counts follow the
suite as it grows (ADR:2026-12-20-java-it-shard-counts-follow-a-time-budget-and-refreshed-timings).
A shard is estimated as its fixed startup, plus its serial classes one after
another, plus its concurrent classes spread over the measured overlap but never
shorter than its longest concurrent class.
"""

from __future__ import annotations

import argparse
import fnmatch
import json
import re
import sys
from dataclasses import dataclass
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_IT_SOURCE_ROOT = (
    REPO_ROOT / "openmetadata-integration-tests/src/test/java"
)
DEFAULT_POM_PATH = REPO_ROOT / "openmetadata-integration-tests/pom.xml"
DEFAULT_TIMINGS_PATH = REPO_ROOT / ".github/java-tests/it-timings.json"

POOLS: tuple[str, ...] = ("parallel", "serial", "rdf", "rdf-serial", "multi-node")
# The isolated, rdf-isolated and multi-node Maven lanes turn JUnit parallelism off: their classes
# run one by one.
SERIAL_POOLS = frozenset({"serial", "rdf-serial", "multi-node"})
# The most shards the planner gives a pool.
MAX_SHARDS: dict[str, int] = {
    "parallel": 12,
    "serial": 8,
    "rdf": 4,
    "rdf-serial": 2,
    "multi-node": 1,
}
# A shard is added only if it ends the run's slowest shard at least this much sooner.
MIN_SHARD_GAIN_SECONDS = 30.0


@dataclass(frozen=True)
class PlanModel:
    """How long a shard takes, in the terms the nightly measures.

    startup_seconds: job time outside the test classes (checkout, runtime restore, containers,
    server boot), median about 4 minutes on 20 Dec 2026. parallel_overlap: class-seconds a
    parallel shard completes per wall-clock second (sum of class elapsed / test span), median
    5.6 on the same runs. budget_seconds: a shard estimated past it is reported as a warning;
    it does not size the plan.
    max_run_shards: the hard cap on runners for every profile of one run together; 28 is the
    fixed plan of 19 Dec 2026 (13 per profile) plus each profile's rdf-isolated shard.
    """

    startup_seconds: float = 240.0
    parallel_overlap: float = 5.6
    budget_seconds: float = 900.0
    max_run_shards: int = 28

# Maps each pool to the Maven -DintegrationTests.lane=<profile> value in pom.xml. The serial pool's
# shards (serial-N) are named after the tag their classes carry and run the pom's isolated profile.
POOL_MAVEN_LANE: dict[str, str] = {
    "parallel": "parallel",
    "serial": "isolated",
    "rdf": "rdf",
    "rdf-serial": "rdf-isolated",
    "multi-node": "multi-node",
}

LEGACY_UNSHARDED_LANES = frozenset(
    {"parallel", "global-state", "isolated", "multi-node", "retry-queue", "rdf"}
)

# Each shard's -Dit.test argument must stay below 64 KiB (half of Linux MAX_ARG_STRLEN);
# the planner adds a shard to the pool before a shard reaches this cap
# (ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding).
MAX_IT_TEST_ARG_BYTES = 65_536
# java-it.md I23: a slower class gets its design fixed, then a split by topic. Warn only.
SLOW_CLASS_SECONDS = 300.0

_TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*'
)
_STRING_LITERAL_RE = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"')
_TAG_RE = re.compile(r'@Tag\(\s*"([^"]+)"\s*\)')
# Lane tags are constants in TestLane (ADR:2026-12-08-exclusive-integration-tests-run-in-the-serial-lane).
# A class that also imports the catalog Tag entity writes the JUnit annotation fully qualified.
_TEST_LANE_RE = re.compile(r"@(?:org\.junit\.jupiter\.api\.)?Tag\(\s*TestLane\.([A-Z_]+)\s*\)")
_TEST_TAG_CONSTANT_RE = re.compile(r'String\s+([A-Z_]+)\s*=\s*"([^"]+)"')
TEST_LANE_PATH = "org/openmetadata/it/util/TestLane.java"
# Measurements, not integration tests: no CI lane runs them.
EXCLUDED_TAGS = frozenset({"scale", "benchmark", "load"})
_TEST_METHOD_RE = re.compile(r"@(?:Test|ParameterizedTest|RepeatedTest)\b")
_POM_PROP_RE = re.compile(r"<(integrationTests\.\w+)>([^<]+)</\1>")


@dataclass(frozen=True)
class TestClassInfo:
    simple_name: str
    fqcn: str
    rel_path: str
    pool: str
    is_isolated: bool
    weight_seconds: float
    measured: bool
    test_method_count: int


@dataclass(frozen=True)
class ShardPlan:
    lane_name: str
    pool: str
    maven_lane: str
    classes: tuple[TestClassInfo, ...]
    # The job length the model predicts, startup included (see PlanModel).
    estimated_seconds: float = 0.0

    @property
    def class_seconds(self) -> float:
        return round(sum(cls.weight_seconds for cls in self.classes), 2)

    @property
    def it_test_arg(self) -> str:
        """Longest class first: the IT module's class orderer starts them in this order."""
        ordered = sorted(self.classes, key=lambda c: (-c.weight_seconds, c.fqcn))
        return ",".join(cls.fqcn for cls in ordered)

    def entry(self) -> dict[str, object]:
        return {
            "lane_name": self.lane_name,
            "pool": self.pool,
            "maven_lane": self.maven_lane,
            "it_test": self.it_test_arg,
            "class_count": len(self.classes),
            "class_seconds": self.class_seconds,
            "estimated_seconds": self.estimated_seconds,
            "sharded": True,
        }


def strip_java_comments(source: str) -> str:
    """Remove Java // and /* */ comments while preserving string, text-block, and char literals."""
    return _TOKEN_RE.sub(
        lambda m: " " if m.group(0).startswith(("//", "/*")) else m.group(0),
        source,
    )


def parse_pom_lane_patterns(pom_path: Path) -> dict[str, list[str]]:
    """Extract integrationTests.*Tests comma-separated pattern lists from pom.xml."""
    text = pom_path.read_text(encoding="utf-8")
    props: dict[str, list[str]] = {}
    for match in _POM_PROP_RE.finditer(text):
        key = match.group(1)
        values = [item.strip() for item in match.group(2).split(",") if item.strip()]
        props[key] = values
    required = (
        "integrationTests.multiNodeTests",
        "integrationTests.retryQueueTests",
    )
    missing = [key for key in required if key not in props]
    if missing:
        raise ValueError(f"Missing required pom.xml properties: {', '.join(missing)}")
    # Optional: a class joins these lanes by its TestLane tag instead of a pom list.
    props.setdefault("integrationTests.globalStateTests", [])
    props.setdefault("integrationTests.rdfTests", [])
    return props


def _read_timings(timings_path: Path) -> dict[str, object]:
    if not timings_path.exists():
        return {}
    raw = json.loads(timings_path.read_text(encoding="utf-8"))
    return raw if isinstance(raw, dict) else {}


def load_timings(timings_path: Path, profile: str | None = None) -> dict[str, float]:
    """Load measured per-class durations (seconds) keyed by simple class name or FQCN.

    A profile's own measurements win: the same class runs at a different speed on each
    database and search engine. Classes it has not measured fall back to the shared table.
    """
    raw = _read_timings(timings_path)
    merged: dict[str, float] = {
        str(name): float(seconds) for name, seconds in dict(raw.get("classes", {})).items()
    }
    profiles = raw.get("profiles", {})
    if profile and isinstance(profiles, dict) and isinstance(profiles.get(profile), dict):
        own = dict(profiles[profile].get("classes", {}))
        merged.update({str(name): float(seconds) for name, seconds in own.items()})
    return merged


def load_model(
    timings_path: Path, budget_seconds: float | None = None, max_run_shards: int | None = None
) -> PlanModel:
    """The timing model stored beside the timings, with the measured defaults for gaps."""
    stored = dict(_read_timings(timings_path).get("model", {}))
    default = PlanModel()
    return PlanModel(
        startup_seconds=float(stored.get("startup_seconds", default.startup_seconds)),
        parallel_overlap=max(1.0, float(stored.get("parallel_overlap", default.parallel_overlap))),
        budget_seconds=float(
            budget_seconds or stored.get("budget_seconds", default.budget_seconds)
        ),
        max_run_shards=int(
            max_run_shards or stored.get("max_run_shards", default.max_run_shards)
        ),
    )


def matches_any_pattern(simple_name: str, rel_path: str, patterns: list[str]) -> bool:
    rel_no_ext = rel_path.removesuffix(".java")
    for pattern in patterns:
        if "/" in pattern:
            glob = pattern.replace("**/", "*")
            if fnmatch.fnmatch(rel_path, glob) or fnmatch.fnmatch(rel_no_ext, glob):
                return True
        elif fnmatch.fnmatch(simple_name, pattern) or fnmatch.fnmatch(
            f"{simple_name}.java", pattern
        ):
            return True
    return False


def load_test_lane_values(source_root: Path) -> dict[str, str]:
    """Map each TestLane constant name to its tag value, e.g. SEARCH_CLUSTER -> search-cluster."""
    path = source_root / TEST_LANE_PATH
    text = path.read_text(encoding="utf-8") if path.exists() else ""
    return dict(_TEST_TAG_CONSTANT_RE.findall(text))


def _parse_class_metadata(
    source_root: Path,
) -> tuple[dict[str, dict[str, object]], dict[str, list[str]]]:
    """Scan all Java files keyed by FQCN so cross-package same-stem classes never collide."""
    tag_values = load_test_lane_values(source_root)
    meta: dict[str, dict[str, object]] = {}
    by_stem: dict[str, list[str]] = {}
    for java_file in sorted(source_root.rglob("*.java")):
        stem = java_file.stem
        rel = java_file.relative_to(source_root).as_posix()
        fqcn = rel.removesuffix(".java").replace("/", ".")
        raw = java_file.read_text(encoding="utf-8", errors="ignore")
        cleaned = strip_java_comments(raw)
        decl_match = re.search(
            rf"\b(abstract\s+)?class\s+{re.escape(stem)}\b(?:\s*<[^>]*>)?(?:\s+extends\s+([A-Za-z0-9_.$]+))?",
            cleaned,
        )
        is_abstract = bool(decl_match and decl_match.group(1))
        has_concrete_class = bool(decl_match and not is_abstract)
        parent = decl_match.group(2) if decl_match and decl_match.group(2) else None
        header = cleaned[: decl_match.start()] if decl_match else ""
        tags = set(_TAG_RE.findall(header)) | {
            tag_values.get(name, name.lower().replace("_", "-"))
            for name in _TEST_LANE_RE.findall(header)
        }
        # Strip string literals before scanning for Resources.GLOBAL so log messages don't match.
        code_no_strings = _STRING_LITERAL_RE.sub('""', cleaned)
        is_isolated = "@Isolated" in header or "Resources.GLOBAL" in code_no_strings
        test_methods = len(_TEST_METHOD_RE.findall(cleaned))
        meta[fqcn] = {
            "simple_name": stem,
            "rel_path": rel,
            "fqcn": fqcn,
            "package": fqcn.rpartition(".")[0],
            "has_concrete_class": has_concrete_class,
            "parent": parent,
            "tags": tags,
            "is_isolated": is_isolated,
            "test_methods": test_methods,
        }
        by_stem.setdefault(stem, []).append(fqcn)
    return meta, by_stem


def _resolve_parent_fqcn(
    parent_ref: str | None,
    current_package: str,
    meta: dict[str, dict[str, object]],
    by_stem: dict[str, list[str]],
) -> str | None:
    if not parent_ref:
        return None
    if parent_ref in meta:
        return parent_ref
    same_pkg = f"{current_package}.{parent_ref}" if current_package else parent_ref
    if same_pkg in meta:
        return same_pkg
    candidates = by_stem.get(parent_ref.split(".")[-1], [])
    return candidates[0] if len(candidates) == 1 else None


def _resolve_inherited(
    fqcn: str,
    meta: dict[str, dict[str, object]],
    by_stem: dict[str, list[str]],
) -> tuple[set[str], bool]:
    tags: set[str] = set()
    isolated = False
    visited: set[str] = set()
    current: str | None = fqcn
    while current and current in meta and current not in visited:
        visited.add(current)
        entry = meta[current]
        tags |= entry["tags"]  # type: ignore[operator]
        isolated = isolated or bool(entry["is_isolated"])
        current = _resolve_parent_fqcn(
            entry["parent"],  # type: ignore[arg-type]
            str(entry["package"]),
            meta,
            by_stem,
        )
    return tags, isolated


def discover_test_classes(
    source_root: Path = DEFAULT_IT_SOURCE_ROOT,
    pom_path: Path = DEFAULT_POM_PATH,
    timings_path: Path = DEFAULT_TIMINGS_PATH,
    profile: str | None = None,
    seed_timings_path: Path | None = None,
) -> list[TestClassInfo]:
    """Discover and classify all runnable integration test classes.

    seed_timings_path (the checked-in timings) fills classes timings_path has not measured.
    """
    pom_props = parse_pom_lane_patterns(pom_path)
    timings = load_timings(seed_timings_path, profile) if seed_timings_path else {}
    timings.update(load_timings(timings_path, profile))
    meta, by_stem = _parse_class_metadata(source_root)

    multi_pats = pom_props["integrationTests.multiNodeTests"]
    global_pats = pom_props["integrationTests.globalStateTests"]
    retry_pats = pom_props["integrationTests.retryQueueTests"]
    rdf_pats = pom_props["integrationTests.rdfTests"]

    discovered: list[TestClassInfo] = []
    for fqcn, entry in sorted(meta.items()):
        simple_name = str(entry["simple_name"])
        if not (simple_name.endswith("IT") or simple_name.endswith("Test")):
            continue
        if not entry["has_concrete_class"]:
            continue

        rel_path = str(entry["rel_path"])

        # Exclude suites owned by separate dedicated profiles (ui-it, scale-it).
        if simple_name.endswith("UIIT"):
            continue
        if rel_path.startswith(
            (
                "org/openmetadata/it/tests/search/scale/",
                "org/openmetadata/it/tests/security/scale/",
            )
        ):
            continue

        tags, is_isolated = _resolve_inherited(fqcn, meta, by_stem)
        if tags & EXCLUDED_TAGS:
            continue
        # The nightly search-it suite owns search-cluster classes; a serial one also runs here.
        if "search-cluster" in tags and "serial" not in tags:
            continue

        if (
            matches_any_pattern(simple_name, rel_path, multi_pats)
            or "multi-node" in tags
        ):
            pool = "multi-node"
        elif matches_any_pattern(simple_name, rel_path, global_pats) or matches_any_pattern(
            simple_name, rel_path, retry_pats
        ):
            pool = "serial"
            is_isolated = True
        elif "rdf" in tags or matches_any_pattern(simple_name, rel_path, rdf_pats):
            # An rdf class that must run alone keeps RDF on, so it runs in the rdf lane's own
            # isolated fork, not in the serial lane.
            pool = "rdf-serial" if is_isolated or "serial" in tags else "rdf"
        elif is_isolated or "serial" in tags:
            pool = "serial"
            is_isolated = True
        else:
            pool = "parallel"

        test_methods = int(entry["test_methods"])  # type: ignore[arg-type]
        if fqcn in timings:
            weight = max(0.5, timings[fqcn])
            measured = True
        elif simple_name in timings:
            weight = max(0.5, timings[simple_name])
            measured = True
        else:
            weight = round(max(5.0, 2.5 * max(test_methods, 1)), 2)
            measured = False

        discovered.append(
            TestClassInfo(
                simple_name=simple_name,
                fqcn=fqcn,
                rel_path=rel_path,
                pool=pool,
                is_isolated=is_isolated,
                weight_seconds=weight,
                measured=measured,
                test_method_count=test_methods,
            )
        )
    return discovered


def _is_serial(cls: TestClassInfo, pool: str) -> bool:
    return pool in SERIAL_POOLS or cls.is_isolated


class _Bin:
    """A shard being filled, with the running totals the estimate needs."""

    def __init__(self, pool: str, model: PlanModel) -> None:
        self.pool = pool
        self.model = model
        self.classes: list[TestClassInfo] = []
        self.serial = 0.0
        self.concurrent = 0.0
        self.longest = 0.0

    def estimate(self, extra: TestClassInfo | None = None) -> float:
        serial, concurrent, longest = self.serial, self.concurrent, self.longest
        if extra is not None and _is_serial(extra, self.pool):
            serial += extra.weight_seconds
        elif extra is not None:
            concurrent += extra.weight_seconds
            longest = max(longest, extra.weight_seconds)
        spread = max(concurrent / self.model.parallel_overlap, longest)
        return self.model.startup_seconds + serial + spread

    def add(self, cls: TestClassInfo) -> None:
        self.classes.append(cls)
        if _is_serial(cls, self.pool):
            self.serial += cls.weight_seconds
        else:
            self.concurrent += cls.weight_seconds
            self.longest = max(self.longest, cls.weight_seconds)


def estimate_seconds(classes: list[TestClassInfo], pool: str, model: PlanModel) -> float:
    """The job length the model predicts for one shard holding these classes."""
    shard = _Bin(pool, model)
    for cls in classes:
        shard.add(cls)
    return round(shard.estimate(), 1)


def _pack(items: list[TestClassInfo], num_shards: int, pool: str, model: PlanModel) -> list[_Bin]:
    """Give each class, serial ones first and then longest first, to the shard it lengthens least.

    Minimising the estimate rather than the summed seconds keeps two long concurrent classes
    apart: a shard's estimate never drops below its longest concurrent class.
    """
    bins = [_Bin(pool, model) for _ in range(num_shards)]
    ordered = sorted(items, key=lambda c: (not _is_serial(c, pool), -c.weight_seconds, c.fqcn))
    for item in ordered:
        index = min(
            range(num_shards), key=lambda i: (bins[i].estimate(item), len(bins[i].classes), i)
        )
        bins[index].add(item)
    return bins


def _it_test_bytes(classes: list[TestClassInfo]) -> int:
    return len(",".join(cls.fqcn for cls in classes).encode("utf-8"))


def _pool_classes(classes: list[TestClassInfo]) -> dict[str, list[TestClassInfo]]:
    return {pool: [c for c in classes if c.pool == pool] for pool in POOLS}


def _slowest(bins: list[_Bin]) -> float:
    return max(b.estimate() for b in bins)


def _fits_argv(bins: list[_Bin]) -> bool:
    return all(_it_test_bytes(b.classes) < MAX_IT_TEST_ARG_BYTES for b in bins)


def allocate_shards(
    groups: dict[tuple[str, str], list[TestClassInfo]], model: PlanModel
) -> dict[tuple[str, str], int]:
    """How many shards each (profile, pool) group gets so the run's slowest shard ends earliest.

    Every group starts at one shard (more only if its -Dit.test list would be too long). The next
    shard always goes to the group whose slowest shard is the run's slowest, the bottleneck, until
    the run holds model.max_run_shards shards, the bottleneck is at its pool cap, or no number of
    the runners left would shorten it by MIN_SHARD_GAIN_SECONDS per added shard. Looking past the
    next shard matters: whole classes can leave n+1 shards no faster than n, yet n+2 faster. For a
    min-max goal where more shards never slow a group down, feeding the bottleneck is optimal.
    """
    cache: dict[tuple[tuple[str, str], int], list[_Bin]] = {}

    def packed(group: tuple[str, str], n: int) -> list[_Bin]:
        if (group, n) not in cache:
            cache[(group, n)] = _pack(groups[group], n, group[1], model)
        return cache[(group, n)]

    limit = {g: min(MAX_SHARDS[g[1]], len(cls)) for g, cls in groups.items()}
    counts = {g: 1 for g in groups}
    for g in groups:
        while counts[g] < limit[g] and not _fits_argv(packed(g, counts[g])):
            counts[g] += 1
    if sum(counts.values()) > model.max_run_shards:
        raise ValueError(
            f"max_run_shards {model.max_run_shards} is below the {sum(counts.values())} shards "
            f"the run's {len(groups)} non-empty pools need at least"
        )
    while sum(counts.values()) < model.max_run_shards:
        bottleneck = max(groups, key=lambda g: (_slowest(packed(g, counts[g])), g))
        n = counts[bottleneck]
        if n >= limit[bottleneck]:
            break
        now = _slowest(packed(bottleneck, n))
        reach = min(limit[bottleneck], n + model.max_run_shards - sum(counts.values()))
        gain = max((now - _slowest(packed(bottleneck, k))) / (k - n) for k in range(n + 1, reach + 1))
        if gain < MIN_SHARD_GAIN_SECONDS:
            break
        counts[bottleneck] = n + 1
    return counts


def run_shard_counts(
    classes_by_profile: dict[str, list[TestClassInfo]], model: PlanModel
) -> dict[str, dict[str, int]]:
    """Each profile's shard count per pool, sharing the run's runners (see allocate_shards).

    Every profile's plan job runs this over the same inputs, so all reach the same split.
    """
    groups = {
        (profile, pool): cls
        for profile, classes in classes_by_profile.items()
        for pool, cls in _pool_classes(classes).items()
        if cls
    }
    counts: dict[str, dict[str, int]] = {profile: {} for profile in classes_by_profile}
    for (profile, pool), n in allocate_shards(groups, model).items():
        counts[profile][pool] = n
    return counts


def build_all_shards(
    classes: list[TestClassInfo],
    model: PlanModel | None = None,
    shard_counts: dict[str, int] | None = None,
) -> dict[str, ShardPlan]:
    """Partition all discovered classes into named shards and verify partition invariants.

    shard_counts pins each pool's shard count; without it, these classes alone get the run's
    runners (run_shard_counts with one profile).
    """
    model = model or PlanModel()
    for cls in classes:
        if cls.pool not in POOLS:
            raise ValueError(f"Unknown pool {cls.pool!r} for {cls.fqcn}")
    by_pool = _pool_classes(classes)
    counts = shard_counts or run_shard_counts({"": classes}, model)[""]

    shards: dict[str, ShardPlan] = {}
    for pool in POOLS:
        if not by_pool[pool]:
            continue
        count = counts[pool]
        if len(by_pool[pool]) < count:
            raise ValueError(f"Pool {pool!r} has only {len(by_pool[pool])} classes for {count} shards")
        for index, shard in enumerate(_pack(by_pool[pool], count, pool, model), start=1):
            # Lanes are always numbered, so none collides with a legacy unsharded lane name.
            lane_name = f"{pool}-{index}"
            shards[lane_name] = ShardPlan(
                lane_name=lane_name,
                pool=pool,
                maven_lane=POOL_MAVEN_LANE[pool],
                classes=tuple(sorted(shard.classes, key=lambda c: c.fqcn)),
                estimated_seconds=round(shard.estimate(), 1),
            )

    verify_partition(classes, shards)
    return shards


def over_budget(shards: dict[str, ShardPlan], model: PlanModel) -> list[str]:
    """Lanes the model expects to run past the budget even with the runners the run has."""
    return [name for name, shard in shards.items() if shard.estimated_seconds > model.budget_seconds]


def slow_classes(classes: list[TestClassInfo]) -> list[str]:
    """Measured classes over the I23 limit, slowest first."""
    slow = [cls for cls in classes if cls.measured and cls.weight_seconds > SLOW_CLASS_SECONDS]
    return [cls.fqcn for cls in sorted(slow, key=lambda c: (-c.weight_seconds, c.fqcn))]


def verify_partition(
    classes: list[TestClassInfo], shards: dict[str, ShardPlan]
) -> None:
    """Fail closed if any runnable class is dropped, duplicated, or exceeds argv bounds."""
    expected = {cls.fqcn for cls in classes}
    seen: dict[str, str] = {}
    for lane_name, shard in shards.items():
        if not shard.classes:
            raise ValueError(f"Shard {lane_name!r} is empty")
        arg_bytes = len(shard.it_test_arg.encode("utf-8"))
        if arg_bytes >= MAX_IT_TEST_ARG_BYTES:
            raise ValueError(
                f"Shard {lane_name!r} -Dit.test length ({arg_bytes} bytes) "
                f"exceeds limit {MAX_IT_TEST_ARG_BYTES}"
            )
        for cls in shard.classes:
            if cls.fqcn in seen:
                raise ValueError(
                    f"Duplicate class {cls.fqcn} in {seen[cls.fqcn]!r} and {lane_name!r}"
                )
            seen[cls.fqcn] = lane_name

    missing = expected - seen.keys()
    extra = seen.keys() - expected
    if missing or extra:
        raise ValueError(
            f"Partition mismatch: {len(missing)} missing, {len(extra)} unexpected"
        )


def resolve_lane(
    lane_name: str,
    classes: list[TestClassInfo],
    model: PlanModel | None = None,
    shard_counts: dict[str, int] | None = None,
) -> dict[str, object]:
    """Resolve a CI matrix lane name to Maven lane profile and optional -Dit.test list."""
    shards = build_all_shards(classes, model, shard_counts)
    if lane_name in shards:
        return shards[lane_name].entry()
    if lane_name in LEGACY_UNSHARDED_LANES:
        return {
            "lane_name": lane_name,
            "pool": lane_name,
            "maven_lane": lane_name,
            "it_test": "",
            "class_count": 0,
            "class_seconds": 0.0,
            "estimated_seconds": 0.0,
            "sharded": False,
        }
    known = ", ".join(sorted([*shards.keys(), *LEGACY_UNSHARDED_LANES]))
    raise ValueError(f"Unknown integration test lane {lane_name!r}. Known: {known}")


def build_plan(
    classes: list[TestClassInfo], model: PlanModel, shards: dict[str, ShardPlan]
) -> dict[str, object]:
    """Everything the CI shard jobs need, so no shard re-plans against different timings."""
    return {
        "total_classes": len(classes),
        "model": {
            "startup_seconds": model.startup_seconds,
            "parallel_overlap": model.parallel_overlap,
            "budget_seconds": model.budget_seconds,
            "max_run_shards": model.max_run_shards,
        },
        "lanes": list(shards),
        "over_budget": over_budget(shards, model),
        "slow_classes": slow_classes(classes),
        "shards": {name: shard.entry() for name, shard in shards.items()},
    }


def _write_github_output(output_path: Path, values: dict[str, object]) -> None:
    with output_path.open("a", encoding="utf-8") as fh:
        for key, value in values.items():
            text = json.dumps(value, separators=(",", ":")) if isinstance(value, (dict, list)) else value
            fh.write(f"{key}={str(text).lower() if isinstance(value, bool) else text}\n")


def _print_partition(classes: list[TestClassInfo], shards: dict[str, ShardPlan], model: PlanModel) -> None:
    print(
        f"Verified partition: {len(classes)} runnable classes across {len(shards)} shards "
        f"(budget {model.budget_seconds / 60.0:.1f}m)"
    )
    for name, shard in shards.items():
        iso_cnt = sum(1 for c in shard.classes if c.is_isolated)
        est_cnt = sum(1 for c in shard.classes if not c.measured)
        arg_kb = len(shard.it_test_arg.encode("utf-8")) / 1024.0
        print(
            f"  {name:12s}  lane={shard.maven_lane:10s}  "
            f"classes={len(shard.classes):3d} (iso={iso_cnt:2d}, unmeasured={est_cnt:2d})  "
            f"sum={shard.class_seconds:7.1f}s  estimate={shard.estimated_seconds / 60.0:5.1f}m  "
            f"arg={arg_kb:4.1f}KB"
        )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--lane", help="Shard or legacy lane name to resolve")
    mode.add_argument(
        "--verify-partition",
        action="store_true",
        help="Verify full partition completeness and print per-shard summary",
    )
    mode.add_argument(
        "--plan",
        action="store_true",
        help="Print every shard with its -Dit.test list; with --github-output, write lanes and plan",
    )
    parser.add_argument("--profile", help="CI profile label whose own timings to prefer")
    parser.add_argument("--budget-seconds", type=float, help="Override the job-length budget")
    parser.add_argument("--max-run-shards", type=int, help="Override the run's runner cap")
    parser.add_argument("--github-output", type=Path, help="Append step outputs here")
    parser.add_argument(
        "--it-test-file",
        type=Path,
        help="Write the comma-separated -Dit.test value to this file",
    )
    parser.add_argument(
        "--source-root", type=Path, default=DEFAULT_IT_SOURCE_ROOT
    )
    parser.add_argument("--pom", type=Path, default=DEFAULT_POM_PATH)
    parser.add_argument("--timings", type=Path, default=DEFAULT_TIMINGS_PATH)
    parser.add_argument(
        "--seed-timings",
        type=Path,
        default=DEFAULT_TIMINGS_PATH,
        help="Checked-in timings: the model always comes from here, and its classes fill gaps",
    )
    parser.add_argument("--format", choices=("text", "json"), default="text")
    args = parser.parse_args(argv)

    def discover(profile: str | None) -> list[TestClassInfo]:
        return discover_test_classes(
            args.source_root, args.pom, args.timings, profile, args.seed_timings
        )

    classes = discover(args.profile)
    # The checked-in model wins over the refreshed copy, so a recalibration takes effect.
    model = load_model(args.seed_timings, args.budget_seconds, args.max_run_shards)
    # A CI profile shares the run's runners with the other CI profiles in the timings.
    run_profiles = sorted(dict(_read_timings(args.seed_timings).get("profiles", {})))
    shard_counts = None
    if args.profile in run_profiles:
        by_profile = {p: classes if p == args.profile else discover(p) for p in run_profiles}
        shard_counts = run_shard_counts(by_profile, model)[args.profile]
    shards = build_all_shards(classes, model, shard_counts)
    plan = build_plan(classes, model, shards)

    if args.plan and args.github_output:
        _write_github_output(args.github_output, {"lanes": plan["lanes"], "plan": plan["shards"]})
    if not args.lane and args.format == "json":
        print(json.dumps(plan, indent=2))
    elif not args.lane:
        _print_partition(classes, shards, model)
    for lane in plan["over_budget"]:  # type: ignore[union-attr]
        minutes = shards[lane].estimated_seconds / 60.0
        print(
            f"::warning::Java IT shard {lane} is estimated at {minutes:.1f}m, over the "
            f"{model.budget_seconds / 60.0:.1f}m budget within the shard caps "
            f"(pool cap, run cap {model.max_run_shards})",
            file=sys.stderr if args.format == "json" else sys.stdout,
        )
    if not args.lane:
        for fqcn in plan["slow_classes"]:  # type: ignore[union-attr]
            print(
                f"::warning::Java IT class {fqcn} runs over {SLOW_CLASS_SECONDS:.0f}s: "
                "fix its design, then split it by topic if still slow (java-it.md I23)",
                file=sys.stderr if args.format == "json" else sys.stdout,
            )
        return 0

    resolved = resolve_lane(args.lane, classes, model, shard_counts)
    if args.it_test_file:
        args.it_test_file.parent.mkdir(parents=True, exist_ok=True)
        args.it_test_file.write_text(str(resolved["it_test"]), encoding="utf-8")
    if args.github_output:
        _write_github_output(
            args.github_output,
            {key: resolved[key] for key in ("maven_lane", "class_count", "estimated_seconds", "sharded", "it_test")},
        )

    if args.format == "json":
        print(json.dumps(resolved, indent=2))
    else:
        print(
            f"Lane {resolved['lane_name']} -> maven_lane={resolved['maven_lane']} "
            f"classes={resolved['class_count']} "
            f"estimated_seconds={resolved['estimated_seconds']}"
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
