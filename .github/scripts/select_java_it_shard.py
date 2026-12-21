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
uses Longest Processing Time (LPT) bin-packing against measured per-class
durations (.github/java-tests/it-timings.json) so every CI shard completes well
under the 20-minute wall-clock budget with zero skipped or duplicated classes.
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

SHARD_COUNTS: dict[str, int] = {
    "parallel": 6,
    "isolated": 4,
    "rdf": 2,
    "multi-node": 1,
}

# Maps each pool to the Maven -DintegrationTests.lane=<profile> value in pom.xml.
POOL_MAVEN_LANE: dict[str, str] = {
    "parallel": "parallel",
    "isolated": "isolated",
    "rdf": "rdf",
    "multi-node": "multi-node",
}

LEGACY_UNSHARDED_LANES = frozenset(
    {"parallel", "global-state", "isolated", "multi-node", "retry-queue", "rdf"}
)

# Each shard's -Dit.test argument must stay below 64 KiB (half of Linux MAX_ARG_STRLEN);
# raise SHARD_COUNTS before this cap (ADR:2026-12-19-java-it-consolidates-to-two-profiles-with-measured-time-sharding).
MAX_IT_TEST_ARG_BYTES = 65_536

_TOKEN_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|/\*[\s\S]*?\*/|//[^\n]*'
)
_STRING_LITERAL_RE = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"')
_TAG_RE = re.compile(r'@Tag\(\s*"([^"]+)"\s*\)')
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

    @property
    def estimated_seconds(self) -> float:
        return round(sum(cls.weight_seconds for cls in self.classes), 2)

    @property
    def it_test_arg(self) -> str:
        return ",".join(cls.fqcn for cls in self.classes)


def expected_shard_lanes(
    shard_counts: dict[str, int] | None = None,
) -> list[str]:
    """Return the canonical ordered list of CI shard lane names."""
    counts = shard_counts or SHARD_COUNTS
    lanes: list[str] = []
    for pool, count in counts.items():
        if count == 1:
            lanes.append(pool)
        else:
            lanes.extend(f"{pool}-{idx}" for idx in range(1, count + 1))
    return lanes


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
        "integrationTests.globalStateTests",
        "integrationTests.multiNodeTests",
        "integrationTests.retryQueueTests",
        "integrationTests.rdfTests",
    )
    missing = [key for key in required if key not in props]
    if missing:
        raise ValueError(f"Missing required pom.xml properties: {', '.join(missing)}")
    return props


def load_timings(timings_path: Path) -> dict[str, float]:
    """Load measured per-class durations (seconds) keyed by simple class name or FQCN."""
    if not timings_path.exists():
        return {}
    raw = json.loads(timings_path.read_text(encoding="utf-8"))
    classes = raw.get("classes", raw) if isinstance(raw, dict) else {}
    return {str(name): float(seconds) for name, seconds in classes.items()}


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


def _parse_class_metadata(
    source_root: Path,
) -> tuple[dict[str, dict[str, object]], dict[str, list[str]]]:
    """Scan all Java files keyed by FQCN so cross-package same-stem classes never collide."""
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
        tags = set(_TAG_RE.findall(header))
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
) -> list[TestClassInfo]:
    """Discover and classify all runnable integration test classes."""
    pom_props = parse_pom_lane_patterns(pom_path)
    timings = load_timings(timings_path)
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
        if tags & {"scale", "benchmark"}:
            continue

        # Check explicit pom.xml lane membership BEFORE excluding search-it direct children,
        # so global-state classes living under tests/search/ (e.g. DataAssetChartScopeIT) stay included.
        if (
            matches_any_pattern(simple_name, rel_path, multi_pats)
            or "multi-node" in tags
        ):
            pool = "multi-node"
        elif matches_any_pattern(simple_name, rel_path, global_pats) or matches_any_pattern(
            simple_name, rel_path, retry_pats
        ):
            pool = "isolated"
            is_isolated = True
        elif matches_any_pattern(simple_name, rel_path, rdf_pats):
            pool = "rdf"
        elif fnmatch.fnmatch(rel_path, "org/openmetadata/it/tests/search/*IT.java") and "/" not in rel_path.removeprefix("org/openmetadata/it/tests/search/"):
            # Dedicated search-it profile owns direct children of tests/search/*IT.java not in global-state.
            continue
        elif is_isolated:
            pool = "isolated"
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


def _lpt_pack(items: list[TestClassInfo], num_shards: int) -> list[list[TestClassInfo]]:
    """Assign items to num_shards bins with Longest Processing Time (LPT) first."""
    if num_shards < 1:
        raise ValueError(f"num_shards must be >= 1, got {num_shards}")
    bins: list[list[TestClassInfo]] = [[] for _ in range(num_shards)]
    loads: list[float] = [0.0] * num_shards

    def assign(group: list[TestClassInfo]) -> None:
        ordered = sorted(group, key=lambda c: (-c.weight_seconds, c.fqcn))
        for item in ordered:
            # Break ties by smallest current load, then fewest classes, then lowest index.
            idx = min(range(num_shards), key=lambda i: (loads[i], len(bins[i]), i))
            bins[idx].append(item)
            loads[idx] += item.weight_seconds

    # Place @Isolated classes first so mixed pools (like rdf) balance serial classes evenly too.
    isolated_items = [item for item in items if item.is_isolated]
    concurrent_items = [item for item in items if not item.is_isolated]
    if isolated_items and concurrent_items:
        assign(isolated_items)
        assign(concurrent_items)
    else:
        assign(items)

    return [sorted(bucket, key=lambda c: c.fqcn) for bucket in bins]


def build_all_shards(
    classes: list[TestClassInfo],
    shard_counts: dict[str, int] | None = None,
) -> dict[str, ShardPlan]:
    """Partition all discovered classes into named shards and verify partition invariants."""
    counts = shard_counts or SHARD_COUNTS
    by_pool: dict[str, list[TestClassInfo]] = {pool: [] for pool in counts}
    for cls in classes:
        if cls.pool not in by_pool:
            raise ValueError(f"Unknown pool {cls.pool!r} for {cls.fqcn}")
        by_pool[cls.pool].append(cls)

    shards: dict[str, ShardPlan] = {}
    for pool, count in counts.items():
        pool_classes = by_pool[pool]
        if len(pool_classes) < count:
            raise ValueError(
                f"Pool {pool!r} has only {len(pool_classes)} classes for {count} shards"
            )
        buckets = _lpt_pack(pool_classes, count)
        maven_lane = POOL_MAVEN_LANE[pool]
        for index, bucket in enumerate(buckets, start=1):
            lane_name = pool if count == 1 else f"{pool}-{index}"
            shards[lane_name] = ShardPlan(
                lane_name=lane_name,
                pool=pool,
                maven_lane=maven_lane,
                classes=tuple(bucket),
            )

    verify_partition(classes, shards)
    return shards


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
    shard_counts: dict[str, int] | None = None,
) -> dict[str, object]:
    """Resolve a CI matrix lane name to Maven lane profile and optional -Dit.test list."""
    shards = build_all_shards(classes, shard_counts)
    if lane_name in shards:
        shard = shards[lane_name]
        return {
            "lane_name": shard.lane_name,
            "pool": shard.pool,
            "maven_lane": shard.maven_lane,
            "it_test": shard.it_test_arg,
            "class_count": len(shard.classes),
            "estimated_seconds": shard.estimated_seconds,
            "sharded": True,
        }
    if lane_name in LEGACY_UNSHARDED_LANES:
        return {
            "lane_name": lane_name,
            "pool": lane_name,
            "maven_lane": lane_name,
            "it_test": "",
            "class_count": 0,
            "estimated_seconds": 0.0,
            "sharded": False,
        }
    known = ", ".join(sorted([*shards.keys(), *LEGACY_UNSHARDED_LANES]))
    raise ValueError(f"Unknown integration test lane {lane_name!r}. Known: {known}")


def _write_github_output(output_path: Path, resolved: dict[str, object]) -> None:
    with output_path.open("a", encoding="utf-8") as fh:
        fh.write(f"maven_lane={resolved['maven_lane']}\n")
        fh.write(f"class_count={resolved['class_count']}\n")
        fh.write(f"estimated_seconds={resolved['estimated_seconds']}\n")
        fh.write(f"sharded={str(resolved['sharded']).lower()}\n")
        fh.write(f"it_test={resolved['it_test']}\n")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--lane", help="Shard or legacy lane name to resolve")
    parser.add_argument(
        "--verify-partition",
        action="store_true",
        help="Verify full partition completeness and print per-shard summary",
    )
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
    parser.add_argument("--format", choices=("text", "json"), default="text")
    args = parser.parse_args(argv)

    if not args.lane and not args.verify_partition:
        parser.error("Provide --lane <name> or --verify-partition")

    classes = discover_test_classes(args.source_root, args.pom, args.timings)
    shards = build_all_shards(classes)

    if args.verify_partition:
        if args.format == "json":
            summary = {
                "total_classes": len(classes),
                "shards": {
                    name: {
                        "pool": shard.pool,
                        "maven_lane": shard.maven_lane,
                        "class_count": len(shard.classes),
                        "estimated_seconds": shard.estimated_seconds,
                        "it_test_bytes": len(shard.it_test_arg.encode("utf-8")),
                    }
                    for name, shard in shards.items()
                },
            }
            print(json.dumps(summary, indent=2))
        else:
            print(f"Verified partition: {len(classes)} runnable classes across {len(shards)} shards")
            for name, shard in shards.items():
                mins = shard.estimated_seconds / 60.0
                iso_cnt = sum(1 for c in shard.classes if c.is_isolated)
                est_cnt = sum(1 for c in shard.classes if not c.measured)
                arg_kb = len(shard.it_test_arg.encode("utf-8")) / 1024.0
                print(
                    f"  {name:12s}  lane={shard.maven_lane:10s}  "
                    f"classes={len(shard.classes):3d} (iso={iso_cnt:2d}, unmeasured={est_cnt:2d})  "
                    f"sum={shard.estimated_seconds:7.1f}s ({mins:5.1f}m)  arg={arg_kb:4.1f}KB"
                )
        return 0

    resolved = resolve_lane(args.lane, classes)
    if args.it_test_file:
        args.it_test_file.parent.mkdir(parents=True, exist_ok=True)
        args.it_test_file.write_text(str(resolved["it_test"]), encoding="utf-8")
    if args.github_output:
        _write_github_output(args.github_output, resolved)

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
