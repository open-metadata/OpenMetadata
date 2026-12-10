#!/usr/bin/env python3
"""Select Playwright coverage for a diff, by product area.

Selection is a ladder in which every rung only adds specs
(ADR:2026-12-04-playwright-specs-are-selected-by-product-area-and-the-queue-runs-the-plan):

1. changed specs run;
2. areas: a changed file matching an area's sources selects that area's specs;
3. the hand-written `mappings` and the generated import/testId map;
4. reverse-import walk: a changed `src/**` file selects the areas of the
   `src/pages/**` files that import it within `REVERSE_IMPORT_HOPS` hops;
5. smoke: one spec per area, on for any change that is not only specs;
6. full: shared infrastructure, a `core` file the walk cannot bound to
   `CORE_AREA_BOUND` areas, an unmapped code file, or a selection above
   `FULL_SELECTION_RATIO` of the runnable specs.

Three rules keep rung 6 for code that can break a spec:
- files matching the map's `ignored` globs (tests, mocks, docs) are skipped by
  every rung; a changed Playwright spec still runs itself;
- a generated TypeScript type selects the area its schema path names
  (`generatedTypeAreas`) instead of walking imports as `core`;
- a diff whose only code is under `ingestion/` plans `INGESTION_AREA` plus
  smoke: Python reaches a spec only through the nightly ingestion lane.

`schedule` and `workflow_dispatch --full-suite true` run the full suite without
a plan. `merge_group` and `push` plan their diff; in `shadow` selection mode
`merge_group` still runs the full suite and records the plan beside it, and
the workflow passes `--full-suite true` on `push` so it always runs everything.
"""

from __future__ import annotations

import argparse
import fnmatch
import functools
import importlib.util
import json
import os
import re
import subprocess
import sys
from pathlib import Path
from typing import Any


UI_ROOT = "openmetadata-ui/src/main/resources/ui/"
SRC_PREFIX = f"{UI_ROOT}src/"
PAGES_PREFIX = f"{UI_ROOT}src/pages/"
RUNNABLE_SPEC_PREFIX = f"{UI_ROOT}playwright/e2e/"
# Gating events run one representative entity per entity-matrix spec (see
# playwright/utils/entityMatrix.ts); the nightly schedule and manual dispatches
# keep every entity.
REPRESENTATIVE_ENTITY_EVENTS = {"pull_request", "pull_request_target", "merge_group"}
FULL_EVENTS = {"schedule"}
PLANNED_FULL_EVENTS = {"merge_group", "push"}
INGESTION_ROOT = "ingestion/"
INGESTION_AREA = "services-ingestion-agents"
# Never ignored: the module's own `mappings` entry already accounts for it.
NEVER_IGNORED_ROOTS = ("openmetadata-integration-tests/",)
REVERSE_IMPORT_HOPS = 4
CORE_AREA_BOUND = 5
FULL_SELECTION_RATIO = 0.6
# Lazy routes and tabs load components with `import('...')`, which the
# generator's static-import parser does not see.
DYNAMIC_IMPORT_RE = re.compile(r"""\bimport\(\s*['"]([^'"]+)['"]\s*\)""")

# Path prefixes that always mean "product/test code" — a change here that no
# rung maps is treated as "we don't know what to run, so run everything."
# Mirrors the `e2e` filter in the check-changes job so the planner cannot
# escalate on paths that check-changes already excluded. Extend this only for
# genuinely code-bearing roots; adding docs or media paths defeats the
# escalation.
UNMAPPED_CODE_ROOTS = (
    "openmetadata-service/",
    "openmetadata-ui/",
    "openmetadata-ui-core-components/",
    "openmetadata-spec/",
    "openmetadata-integration-tests/",
    "openmetadata-dist/",
    "openmetadata-clients/",
    "openmetadata-sdk/",
    "openmetadata-shaded-deps/",
    "openmetadata-airflow-apis/",
    "openmetadata-mcp/",
    "openmetadata-k8s-operator/",
    "common/",
    "openspec/",
    "ingestion/",
    "bootstrap/",
    "conf/",
    "docker/development/",
)


def is_code_path(path: str) -> bool:
    return path.startswith(UNMAPPED_CODE_ROOTS)


def is_spec_path(path: str) -> bool:
    return path.startswith(RUNNABLE_SPEC_PREFIX) and path.endswith(".spec.ts")


def is_ignored(path: str, impact_map: dict[str, Any]) -> bool:
    return (
        not is_spec_path(path)
        and not path.startswith(NEVER_IGNORED_ROOTS)
        and matches(path, impact_map.get("ignored", []))
    )


def generated_type_area(path: str, impact_map: dict[str, Any]) -> str | None:
    prefixes = [
        prefix for prefix in impact_map.get("generatedTypeAreas", {}) if path.startswith(prefix)
    ]
    return impact_map["generatedTypeAreas"][max(prefixes, key=len)] if prefixes else None


def push_changed_files(before: str, head: str = "HEAD") -> list[str] | None:
    """Files the push changed; `HEAD~1..HEAD` when `before` is zero or unreachable."""
    ranges = [] if not before or set(before) == {"0"} else [(before, head)]
    for base, tip in ranges + [(f"{head}~1", head)]:
        result = subprocess.run(
            ["git", "diff", "--name-only", "--no-renames", base, tip],
            capture_output=True,
            text=True,
            check=False,
        )
        if result.returncode == 0:
            return result.stdout.split()
    return None


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--event-name", required=True)
    parser.add_argument("--changed-files", type=Path)
    parser.add_argument("--impact-map", type=Path, required=True)
    parser.add_argument(
        "--generated-impact-map",
        type=Path,
        help=(
            "Source→spec map written by generate_playwright_impact_map.py at "
            "plan time. Its mappings are appended to the hand-written ones."
        ),
    )
    parser.add_argument("--full-suite", choices=("true", "false"), default="false")
    parser.add_argument(
        "--push-before",
        default="",
        help="push only: github.event.before; the plan covers before..HEAD.",
    )
    parser.add_argument(
        "--selection-mode",
        choices=("shadow", "enforce"),
        default="enforce",
        help="shadow: merge_group runs the full suite and records the plan.",
    )
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument(
        "--plan-output",
        type=Path,
        help="Also write the computed plan here (differs from --output in shadow).",
    )
    parser.add_argument("--summary-output", type=Path, help="Markdown plan summary.")
    parser.add_argument("--github-output", type=Path)
    return parser.parse_args()


def matches(path: str, patterns: list[str]) -> bool:
    return any(fnmatch.fnmatchcase(path, pattern) for pattern in patterns)


def add_selection(
    selected: dict[str, set[str]], entry: dict[str, Any], repo_root: Path
) -> None:
    projects = set(entry.get("projects", ["auto"]))
    for pattern in entry.get("specs", []):
        absolute_pattern = repo_root / UI_ROOT / pattern
        matches_for_pattern = sorted(
            repo_root.glob(str(absolute_pattern.relative_to(repo_root)))
        )
        if matches_for_pattern:
            specs = [
                str(path.relative_to(repo_root / UI_ROOT))
                for path in matches_for_pattern
            ]
        else:
            specs = [pattern]
        for spec in specs:
            selected.setdefault(spec, set()).update(projects)


def is_mapped_file(path: str, impact_map: dict[str, Any]) -> bool:
    return (
        matches(path, impact_map["sharedInfrastructure"])
        or is_spec_path(path)
        or any(matches(path, mapping["sources"]) for mapping in impact_map["mappings"])
    )


def runnable_specs(repo_root: Path, delegated: list[str]) -> list[str]:
    spec_root = repo_root / RUNNABLE_SPEC_PREFIX
    return sorted(
        spec
        for spec in (
            path.relative_to(repo_root / UI_ROOT).as_posix()
            for path in spec_root.rglob("*.spec.ts")
        )
        if not matches(spec, delegated)
    )


def area_smoke(impact_map: dict[str, Any]) -> list[dict[str, Any]]:
    """Per-area smoke entries; a legacy top-level `smoke` list still counts."""
    return [{"specs": [area["smoke"]]} for area in impact_map.get("areas", [])] + list(
        impact_map.get("smoke", [])
    )


def _load_generator():
    path = Path(__file__).with_name("generate_playwright_impact_map.py")
    spec = importlib.util.spec_from_file_location("generate_playwright_impact_map", path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ReverseImports:
    """Importers of every `src/**` file, built once, using the generator's resolver."""

    def __init__(self, repo_root: Path):
        generator = _load_generator()
        self.repo_root = repo_root
        self.importers: dict[str, set[str]] = {}
        src_root = (repo_root / SRC_PREFIX).resolve()
        root = repo_root.resolve()
        for source in src_root.rglob("*.ts*"):
            if source.suffix not in (".ts", ".tsx"):
                continue
            importer = source.relative_to(root).as_posix()
            if not generator.is_product_source(importer):
                continue
            text = source.read_text(encoding="utf-8", errors="replace")
            targets = generator.parse_imports(source) + DYNAMIC_IMPORT_RE.findall(text)
            for target in targets:
                resolved = generator.resolve_import(source, target)
                if resolved is None:
                    continue
                try:
                    imported = resolved.relative_to(root).as_posix()
                except ValueError:
                    continue
                self.importers.setdefault(imported, set()).add(importer)

    def pages_reaching(self, path: str) -> set[str]:
        seen = {path}
        frontier = [path]
        for _ in range(REVERSE_IMPORT_HOPS):
            frontier = [
                importer
                for current in frontier
                for importer in self.importers.get(current, ())
                if importer not in seen
            ]
            seen.update(frontier)
        return {file for file in seen if file.startswith(PAGES_PREFIX)}


@functools.lru_cache(maxsize=1)
def reverse_imports(repo_root: Path) -> ReverseImports:
    return ReverseImports(repo_root)


def areas_owning(path: str, areas: list[dict[str, Any]]) -> list[str]:
    return [area["name"] for area in areas if matches(path, area["sources"])]


def full_plan(reason: str, **extra: Any) -> dict[str, Any]:
    return {
        "version": 1,
        "mode": "full",
        "reason": reason,
        "directChangedSpecs": [],
        "selectors": [],
        **extra,
    }


def plan_changes(
    changed_files: list[str], impact_map: dict[str, Any], repo_root: Path
) -> dict[str, Any]:
    areas = impact_map.get("areas", [])
    area_by_name = {area["name"]: area for area in areas}
    delegated = impact_map.get("delegatedSpecs", [])
    core = impact_map.get("core", [])
    selected: dict[str, set[str]] = {}
    area_triggers: dict[str, set[str]] = {}

    delegated_changed_specs: list[str] = []
    deleted_changed_specs: list[str] = []
    direct_changed_specs: list[str] = []
    unmapped_files: list[str] = []
    shared_files: list[str] = []
    unbounded_core_files: list[str] = []
    unowned_pages: set[str] = set()
    ignored_files = [path for path in changed_files if is_ignored(path, impact_map)]
    considered = [path for path in changed_files if path not in ignored_files]
    code_files = [path for path in considered if is_code_path(path)]
    ingestion_only = bool(code_files) and all(
        path.startswith(INGESTION_ROOT) for path in code_files
    )

    for changed_file in considered:
        mapped = False
        # Rung 1: changed specs.
        if is_spec_path(changed_file):
            relative_spec = changed_file.removeprefix(UI_ROOT)
            if not (repo_root / changed_file).is_file():
                deleted_changed_specs.append(relative_spec)
            elif matches(relative_spec, delegated):
                delegated_changed_specs.append(relative_spec)
            else:
                direct_changed_specs.append(relative_spec)
                selected.setdefault(relative_spec, set()).add("auto")
            mapped = True
        if matches(changed_file, impact_map["sharedInfrastructure"]):
            shared_files.append(changed_file)
            mapped = True
        # Rung 2: areas that own the file.
        for name in areas_owning(changed_file, areas):
            area_triggers.setdefault(name, set()).add(changed_file)
            mapped = True
        # Rung 3: hand-written and generated mappings.
        for mapping in impact_map["mappings"]:
            if matches(changed_file, mapping["sources"]):
                add_selection(selected, mapping, repo_root)
                mapped = True
        # Rung 4: reverse-import walk to the pages that reach a UI source.
        walked: set[str] = set()
        bounded = False
        reaches_unowned_page = False
        convention_area = generated_type_area(changed_file, impact_map)
        if ingestion_only and changed_file.startswith(INGESTION_ROOT):
            convention_area = INGESTION_AREA
        if convention_area:
            area_triggers.setdefault(convention_area, set()).add(changed_file)
            mapped = bounded = True
        elif changed_file.startswith(SRC_PREFIX) and (repo_root / changed_file).is_file():
            for page in reverse_imports(repo_root).pages_reaching(changed_file):
                owners = areas_owning(page, areas)
                if not owners:
                    unowned_pages.add(page)
                    reaches_unowned_page = True
                walked.update(owners)
            for name in walked:
                area_triggers.setdefault(name, set()).add(changed_file)
            mapped = mapped or bool(walked)
            # An unowned page means specs the walk cannot name, so it never bounds.
            bounded = 0 < len(walked) <= CORE_AREA_BOUND and not reaches_unowned_page
        if matches(changed_file, core) and not bounded:
            unbounded_core_files.append(changed_file)
            mapped = True
        if not mapped:
            unmapped_files.append(changed_file)

    for name in area_triggers:
        add_selection(selected, area_by_name[name], repo_root)

    # Rung 5: one smoke spec per area, unless the diff is only specs and at
    # least one of them runs (a queue plan must never be empty).
    smoke: dict[str, set[str]] = {}
    specs_only = all(is_spec_path(path) for path in considered)
    if not (specs_only and direct_changed_specs):
        for entry in area_smoke(impact_map):
            add_selection(smoke, entry, repo_root)
        for spec, projects in smoke.items():
            selected.setdefault(spec, set()).update(projects)

    unmapped_code_files = [path for path in unmapped_files if is_code_path(path)]
    if unmapped_files and not unmapped_code_files:
        for entry in impact_map["canary"]:
            add_selection(selected, entry, repo_root)

    selectors = [
        {"spec": spec, "projects": sorted(projects)}
        for spec, projects in sorted(selected.items())
        if not matches(spec, delegated)
    ]
    runnable = runnable_specs(repo_root, delegated)
    ratio = len(selectors) / len(runnable) if runnable else 0.0

    targeted = {
        "version": 1,
        "mode": "targeted",
        "areas": {name: sorted(files) for name, files in sorted(area_triggers.items())},
        "smoke": sorted(smoke),
        "ignoredFiles": ignored_files,
        "unmappedFiles": unmapped_files,
        "unmappedCodeFiles": sorted(unmapped_code_files),
        "sharedInfrastructureFiles": shared_files,
        "unboundedCoreFiles": unbounded_core_files,
        "unownedPages": sorted(unowned_pages),
        # Delegated lanes run under either selection mode, so their failures are
        # not escapes (playwright_selection_escapes.py).
        "delegatedSpecs": delegated,
        "delegatedChangedSpecs": sorted(delegated_changed_specs),
        "deletedChangedSpecs": sorted(deleted_changed_specs),
        "directChangedSpecs": sorted(direct_changed_specs),
        "changedFiles": changed_files,
        "runnableSpecCount": len(runnable),
        "selectors": selectors,
    }
    # Rung 6: the reasons a diff cannot be bounded.
    full_reasons = []
    if shared_files:
        full_reasons.append(f"shared infrastructure changed ({len(shared_files)} files)")
    if unbounded_core_files:
        full_reasons.append(
            f"core files not bounded to <= {CORE_AREA_BOUND} areas "
            f"({len(unbounded_core_files)} files)"
        )
    if unmapped_code_files:
        full_reasons.append(f"unmapped code paths ({len(unmapped_code_files)} files)")
    if ratio > FULL_SELECTION_RATIO:
        full_reasons.append(
            f"selection is {ratio:.0%} of runnable specs "
            f"(> {FULL_SELECTION_RATIO:.0%})"
        )
    if full_reasons:
        # The local planner runs `targetedSelectors` when CI would go full.
        return full_plan(
            "rung 6 (full): " + "; ".join(full_reasons),
            **{
                key: value
                for key, value in targeted.items()
                if key not in ("mode", "selectors")
            },
            targetedSelectors=selectors,
        )
    rungs = [
        f"{len(direct_changed_specs)} changed specs (rung 1)",
        f"{len(area_triggers)} areas (rungs 2+4)",
        f"{len(smoke)} smoke specs (rung 5)",
    ]
    return {
        **targeted,
        "reason": "targeted: " + ", ".join(rungs),
    }


def render_summary(plan: dict[str, Any]) -> str:
    """Markdown for the PR job summary; marker-prefixed so it can be a sticky comment."""
    selectors = plan.get("selectors") or plan.get("targetedSelectors") or []
    lines = [
        "<!-- playwright-plan -->",
        "### Playwright plan",
        "",
        f"**Tier:** {plan['mode']}  ",
        f"**Why:** {plan['reason']}  ",
        f"**Specs:** {'all runnable' if plan['mode'] == 'full' else len(selectors)}"
        f" of {plan.get('runnableSpecCount', '?')}",
        "",
    ]
    if plan.get("areas"):
        lines += ["| Area | Triggered by |", "| --- | --- |"]
        for name, files in plan["areas"].items():
            shown = ", ".join(f"`{file}`" for file in files[:3])
            more = f" and {len(files) - 3} more" if len(files) > 3 else ""
            lines.append(f"| {name} | {shown}{more} |")
        lines.append("")
    for title, key in (
        ("Smoke", "smoke"),
        ("Unmapped files", "unmappedFiles"),
        ("Core files the import walk could not bound", "unboundedCoreFiles"),
        ("Shared infrastructure", "sharedInfrastructureFiles"),
    ):
        if plan.get(key):
            lines.append(f"<details><summary>{title} ({len(plan[key])})</summary>\n")
            lines += [f"- `{item}`" for item in plan[key]]
            lines.append("\n</details>\n")
    lines += [
        "Run it locally against `./docker/run_local_docker.sh -m ui -d mysql`:",
        "",
        "```bash",
        "make playwright_affected_run",
        "```",
        "",
    ]
    return "\n".join(lines)


def write_github_output(path: Path, plan: dict[str, Any]) -> None:
    direct_changed_specs = plan.get("directChangedSpecs", [])
    with path.open("a", encoding="utf-8") as output:
        output.write(f"mode={plan['mode']}\n")
        output.write(f"selection={json.dumps(plan, separators=(',', ':'))}\n")
        output.write(f"selected_count={len(plan['selectors'])}\n")
        output.write(
            "direct_changed_specs="
            f"{json.dumps(direct_changed_specs, separators=(',', ':'))}\n"
        )
        output.write(f"entity_matrix={plan.get('entityMatrix', 'full')}\n")


def read_changed_files(path: Path | None) -> list[str]:
    if not path or not path.exists():
        return []
    return [
        line.strip()
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]


def main() -> None:
    args = parse_args()
    repo_root = Path.cwd()
    impact_map = json.loads(args.impact_map.read_text(encoding="utf-8"))
    if args.generated_impact_map and args.generated_impact_map.exists():
        generated = json.loads(args.generated_impact_map.read_text(encoding="utf-8"))
        impact_map["mappings"] = impact_map.get("mappings", []) + generated.get(
            "mappings", []
        )

    # `push` plans its range for the shadow record but executes in full: the
    # workflow passes --full-suite true, and the cache warmer
    # (populate-playwright-caches.yml) needs the fixture a full run restores.
    changed_files = (
        push_changed_files(args.push_before)
        if args.event_name == "push"
        else read_changed_files(args.changed_files)
    )
    if args.event_name in FULL_EVENTS or (
        args.event_name == "workflow_dispatch" and args.full_suite == "true"
    ):
        plan = full_plan(f"{args.event_name} requires the complete suite")
        executed = plan
    elif changed_files is None:
        plan = full_plan(f"{args.event_name}: the pushed range is unavailable")
        executed = plan
    else:
        plan = plan_changes(changed_files, impact_map, repo_root)
        executed = plan
        if args.event_name == "push" and args.full_suite == "true":
            executed = full_plan(
                "push runs the complete suite; "
                f"the plan ({plan['mode']}) is recorded in plan.json"
            )
        elif args.event_name in PLANNED_FULL_EVENTS and args.selection_mode == "shadow":
            executed = full_plan(
                f"shadow selection: {args.event_name} runs the complete suite; "
                f"the plan ({plan['mode']}) is recorded in plan.json"
            )

    entity_matrix = (
        "representative" if args.event_name in REPRESENTATIVE_ENTITY_EVENTS else "full"
    )
    plan["entityMatrix"] = executed["entityMatrix"] = entity_matrix

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(executed, indent=2) + "\n", encoding="utf-8")
    if args.plan_output:
        args.plan_output.parent.mkdir(parents=True, exist_ok=True)
        args.plan_output.write_text(json.dumps(plan, indent=2) + "\n", encoding="utf-8")
    if args.summary_output:
        args.summary_output.write_text(render_summary(plan), encoding="utf-8")
    github_output = args.github_output or (
        Path(os.environ["GITHUB_OUTPUT"]) if os.environ.get("GITHUB_OUTPUT") else None
    )
    if github_output:
        write_github_output(github_output, executed)


if __name__ == "__main__":
    sys.exit(main())
