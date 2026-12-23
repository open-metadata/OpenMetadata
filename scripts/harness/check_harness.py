#!/usr/bin/env python3
"""Harness-integrity checks — keep the agent-facing config from silently decaying.

The checks emit GitHub Actions **warning** annotations (never failing) unless
run with ``--strict``:

  1. dead-reference       — a path / make target / yarn script / maven goal named in the
                            agent docs or a SKILL.md that no longer resolves
  2. agents-sync          — a CLAUDE.md (or another harness's file) that is not a symlink to
                            the AGENTS.md beside it, a .claude/rules/ file AGENTS.md never
                            names, or a root-to-leaf chain of AGENTS.md past what Codex reads
  3. skill-symlinks       — a real file where a symlink into skills/ is expected, a skill
                            missing from .claude/skills or .agents/skills, or two SKILL.md
                            sharing a name with different content
  4. doc-size             — AGENTS.md > 200 lines, ARCHITECTURE.md > 300, a rule file > 100
  5. rule-globs           — a .claude/rules/ paths: glob that matches zero files
  6. generated-fresh      — docs/generated/** out of date with its source
  7. baseline-freshness   — timing-baseline.json still lists an entire Playwright spec
                            as skipped though the spec has live `test(...)` calls (i.e.
                            the suite was re-enabled without a baseline refresh — the
                            shard planner will under-budget it; see #30812)
  8. java-impact-map      — an integration test no bucket of .github/java-tests/impact-map.json
                            reaches (so `make java_affected` never runs it before a PR), a
                            bucket pattern matching nothing, or an engine the IT pom lacks
  9. decision-records     — a docs/decisions/ record breaking the format, or an ADR citation
                            anywhere in the tree that resolves to no record (the same check
                            fails standalone and as a pre-commit hook)
 10. ontology-packs       — a bundled ontology library pack payload, manifest, README or
                            NOTICE block that no longer matches scripts/ontology-packs/sources.json
 11. skill-discovery      — a missing or stale skill directory in the Claude Code plugin manifest
 12. rule-alignment:      a rule id defined twice or by no rule file, a rule stated outside the
                            rule files, or a retired phrase

Run locally with ``make harness-check`` or ``python3 scripts/harness/check_harness.py``.
Stdlib only; deterministic; safe to run anywhere in the tree.
"""

import importlib.util
import json
import os
import pathlib
import re
import subprocess
import sys

REPO = os.path.abspath(os.path.join(os.path.dirname(os.path.realpath(__file__)), "..", ".."))

# Files whose code-span references are dead-ref checked (check 1). CLAUDE.md is a symlink to
# AGENTS.md, so listing it too would report every dead reference twice.
REF_DOCS = ["AGENTS.md", "ARCHITECTURE.md", "docs/index.md", "docs/design-patterns.md"]
RULES_DIR = ".claude/rules"

# Codex's default project_doc_max_bytes: one budget for every AGENTS.md from the repository root
# down to the working directory. Past it Codex truncates, and says so only in its own log.
CODEX_DEFAULT_BUDGET = 32768
# Another harness's instruction file is allowed only as a symlink to an AGENTS.md.
OTHER_INSTRUCTION_FILES = {"GEMINI.md", ".cursorrules", ".windsurfrules", ".clinerules",
                           "copilot-instructions.md"}

# Path prefixes that legitimately do not exist in a fresh checkout (gitignored /
# build output). References under these are skipped by the dead-ref path check.
EPHEMERAL_PREFIXES = (
    "ingestion/src/metadata/generated",
    "ingestion-core/src/metadata/generated",
    "openmetadata-ui/src/main/resources/ui/node_modules",
    "node_modules",
    "env/",
    "dist/",
)
EPHEMERAL_SUBSTR = ("/target/", "/node_modules/", "/generated/antlr")

# Directories pruned when walking to test a glob (check 1 globs + check 5).
PRUNE_DIRS = {"node_modules", ".git", "target", "dist", "env", ".mvn", ".yarn"}

YARN_BUILTINS = {
    "install", "add", "remove", "upgrade", "upgrade-interactive", "why", "run",
    "global", "dlx", "create", "init", "link", "unlink", "pack", "publish",
    "cache", "config", "node", "exec", "workspaces", "workspace", "info", "list",
    "outdated", "audit", "import", "licenses", "login", "logout", "version",
    "versions", "bin", "check", "autoclean", "policies", "set",
}

MAVEN_PHASES = {
    "pre-clean", "clean", "post-clean", "validate", "initialize", "generate-sources",
    "process-sources", "generate-resources", "process-resources", "compile",
    "process-classes", "generate-test-sources", "test-compile", "test",
    "prepare-package", "package", "pre-integration-test", "integration-test",
    "post-integration-test", "verify", "install", "deploy", "site", "site-deploy",
}
MAVEN_GOAL_ALLOWLIST = {
    "spotless:apply", "spotless:check", "license:check", "license:format",
    "dependency:tree", "help:effective-pom", "versions:display-dependency-updates",
    "clean:clean",
}

class Warn:
    __slots__ = ("check", "file", "line", "message")

    def __init__(self, check, file, line, message):
        self.check = check
        self.file = file
        self.line = line
        self.message = message


def rp(*parts):
    return os.path.join(REPO, *parts)


def read(path):
    with open(rp(path), encoding="utf-8") as handle:
        return handle.read()


def read_lines(path):
    return read(path).splitlines()


# --------------------------------------------------------------------------- globs


def expand_braces(pattern):
    match = re.search(r"\{([^{}]*)\}", pattern)
    if match is None:
        return [pattern]
    out = []
    for option in match.group(1).split(","):
        out.extend(expand_braces(pattern[: match.start()] + option + pattern[match.end():]))
    return out


def glob_to_regex(pattern):
    out = []
    i = 0
    while i < len(pattern):
        if pattern.startswith("**/", i):
            out.append("(?:.*/)?")
            i += 3
        elif pattern.startswith("**", i):
            out.append(".*")
            i += 2
        elif pattern[i] == "*":
            out.append("[^/]*")
            i += 1
        elif pattern[i] == "?":
            out.append("[^/]")
            i += 1
        else:
            out.append(re.escape(pattern[i]))
            i += 1
    return re.compile("^" + "".join(out) + "$")


def glob_has_match(pattern):
    """True if any file in the tree matches the glob (brace-aware, node_modules-pruned)."""
    regexes = [glob_to_regex(p) for p in expand_braces(pattern)]
    for dirpath, dirs, files in os.walk(REPO):
        dirs[:] = [d for d in dirs if d not in PRUNE_DIRS]
        rel_dir = os.path.relpath(dirpath, REPO)
        for name in files:
            rel = name if rel_dir == "." else f"{rel_dir}/{name}"
            rel = rel.replace(os.sep, "/")
            if any(rx.match(rel) for rx in regexes):
                return True
    return False


# ---------------------------------------------------------------- code-span parsing


INLINE_CODE_RE = re.compile(r"`([^`\n]+)`")


def iter_code_spans(text):
    """Yield (lineno, span) for fenced-block lines and inline `code` spans."""
    in_fence = False
    for lineno, line in enumerate(text.splitlines(), start=1):
        stripped = line.strip()
        if stripped.startswith("```") or stripped.startswith("~~~"):
            in_fence = not in_fence
            continue
        if in_fence:
            yield lineno, line
        else:
            for match in INLINE_CODE_RE.finditer(line):
                start, end = match.start(), match.end()
                # Skip a markdown link label — `[`text`](target)` — the target,
                # not the backticked label, is the real reference.
                if start > 0 and line[start - 1] == "[" and end < len(line) and line[end] == "]":
                    continue
                yield lineno, match.group(1)


def clean_word(word):
    return word.strip("`'\"(),;:").rstrip(".")


# ------------------------------------------------------------------- target sources


def makefile_targets():
    targets = set()
    for mf in ("Makefile", "ingestion/Makefile"):
        if not os.path.exists(rp(mf)):
            continue
        for line in read_lines(mf):
            rule = re.match(r"^([A-Za-z0-9_][A-Za-z0-9_.\-]*)\s*:(?!=)", line)
            if rule and rule.group(1) not in (".PHONY", ".DEFAULT_GOAL"):
                targets.add(rule.group(1))
            phony = re.match(r"^\.PHONY\s*:\s*(.+)", line)
            if phony:
                targets.update(phony.group(1).split())
    return targets


def yarn_scripts():
    scripts = set()
    for pkg in (
        "openmetadata-ui/src/main/resources/ui/package.json",
        "openmetadata-ui-core-components/src/main/resources/ui/package.json",
    ):
        if os.path.exists(rp(pkg)):
            scripts.update(json.loads(read(pkg)).get("scripts", {}).keys())
    return scripts


def maven_plugin_prefixes():
    prefixes = set()
    for dirpath, dirs, files in os.walk(REPO):
        dirs[:] = [d for d in dirs if d not in PRUNE_DIRS]
        if "pom.xml" in files:
            for match in re.finditer(r"<artifactId>([a-z0-9.\-]+)</artifactId>",
                                     open(os.path.join(dirpath, "pom.xml"), encoding="utf-8").read()):
                artifact = match.group(1)
                if artifact.endswith("-plugin"):
                    prefixes.add(artifact[: -len("-plugin")].split(".")[-1])
                    prefixes.add(artifact.replace("-maven-plugin", "").replace("-plugin", ""))
    prefixes.update({"spotless", "license", "dependency", "help", "versions", "clean", "surefire", "failsafe"})
    return prefixes


# ------------------------------------------------------------------------- check 1


def repo_roots():
    return set(os.listdir(REPO))


def has_placeholder_brace(word):
    for match in re.finditer(r"\{([^{}]*)\}", word):
        if "," not in match.group(1):
            return True  # {name}, {version} — a template var, not a real brace-set
    return False


def checkable_path(word, roots):
    """A path worth resolving: anchored at a real repo root, not a placeholder/route/fragment."""
    if "/" not in word or word.startswith(("@", "http", "/", ".", "~")):
        return False
    if any(ch in word for ch in "()=<>|$!\\ ") or "..." in word or "…" in word or "://" in word:
        return False
    if has_placeholder_brace(word):
        return False
    first = word.split("/", 1)[0]
    return first in roots


def split_top_commas(value):
    """Split on commas at brace depth 0, so `a,b/{x,y}` -> ['a', 'b/{x,y}']."""
    parts, depth, cur = [], 0, ""
    for ch in value:
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append(cur)
            cur = ""
        else:
            cur += ch
    parts.append(cur)
    return [p.strip() for p in parts if p.strip()]


def path_exists_or_glob(word):
    core = re.sub(r":\d+(-\d+)?$", "", word).rstrip("/")
    if not core:
        return True
    if core.startswith(EPHEMERAL_PREFIXES) or any(s in core for s in EPHEMERAL_SUBSTR):
        return True
    if any(ch in core for ch in "*?["):
        # A glob is satisfied if it matches ANY file (glob_has_match ORs the brace
        # alternatives) — e.g. `*.{ts,tsx,jsx}` is fine even with no .jsx files.
        return glob_has_match(core)
    # A concrete brace-set like `{flyway,native}` asserts every alternative exists.
    return all(os.path.exists(rp(expanded)) for expanded in expand_braces(core))


def first_arg(words, start):
    """First non-flag, non-assignment token after a command (skipping -flags and X=Y)."""
    for token in words[start:]:
        cand = clean_word(token)
        if cand.startswith("-") or "=" in cand or not cand:
            continue
        return cand
    return None


def check_dead_references():
    warnings = []
    roots = repo_roots()
    targets = makefile_targets()
    scripts = yarn_scripts()
    mvn_prefixes = maven_plugin_prefixes()

    files = [f for f in REF_DOCS if os.path.exists(rp(f))]
    if os.path.isdir(rp(RULES_DIR)):
        files += [f"{RULES_DIR}/{n}" for n in sorted(os.listdir(rp(RULES_DIR))) if n.endswith(".md")]
    for dirpath, dirs, filenames in os.walk(rp("skills")):
        # skills/vendor/** is third-party, copied verbatim from upstream. Its
        # paths and commands refer to the projects it came from, so checking
        # them against this repo produces only noise, and we must not "fix" a
        # vendored file anyway — edits are lost on the next refresh.
        dirs[:] = [d for d in dirs if d not in PRUNE_DIRS and d != "vendor"]
        for name in filenames:
            if name == "SKILL.md":
                files.append(os.path.relpath(os.path.join(dirpath, name), REPO))

    for rel in files:
        text = read(rel)
        for lineno, span in iter_code_spans(text):
            words = span.split()
            for raw in words:
                word = clean_word(raw)
                if checkable_path(word, roots) and not path_exists_or_glob(word):
                    warnings.append(Warn("dead-reference", rel, lineno,
                                         f"path does not resolve: `{word}`"))
            # Commands are only trusted at the start of a code span / fenced line
            # (optionally behind a `$ ` shell prompt) — never mid-prose.
            head = re.match(r"^\$?\s*(make|yarn|mvn)\b", span.strip())
            if head is None:
                continue
            cmd = head.group(1)
            cmd_index = next(i for i, w in enumerate(words) if clean_word(w) == cmd)
            arg = first_arg(words, cmd_index + 1)
            if arg is None:
                continue
            if cmd == "make" and re.match(r"^[a-z0-9][a-z0-9_.\-]*$", arg) and arg not in targets:
                warnings.append(Warn("dead-reference", rel, lineno,
                                     f"make target not defined: `make {arg}`"))
            elif cmd == "yarn" and arg not in scripts and arg not in YARN_BUILTINS:
                warnings.append(Warn("dead-reference", rel, lineno,
                                     f"yarn script/command unknown: `yarn {arg}`"))
            elif cmd == "mvn" and re.match(r"^[a-z][a-z0-9-]*:[a-z0-9-]+$", arg):
                if arg not in MAVEN_GOAL_ALLOWLIST and arg.split(":")[0] not in mvn_prefixes:
                    warnings.append(Warn("dead-reference", rel, lineno,
                                         f"maven goal's plugin not found in any pom: `{arg}`"))
    return warnings


# ------------------------------------------------------------------------- check 2


def tracked_files():
    out = subprocess.run(["git", "ls-files"], cwd=REPO, capture_output=True, text=True)
    return out.stdout.splitlines() if out.returncode == 0 else []


def codex_budget():
    if not os.path.isfile(rp(".codex", "config.toml")):
        return CODEX_DEFAULT_BUDGET
    match = re.search(r"^\s*project_doc_max_bytes\s*=\s*(\d+)", read(".codex/config.toml"), re.M)
    return int(match.group(1)) if match else CODEX_DEFAULT_BUDGET


def check_agents_sync():
    """AGENTS.md is the one instruction file; everything else a harness reads is a link to it
    (ADR:2026-10-09-agents-md-is-the-one-instruction-file)."""
    warnings = []
    # skills/vendor/** ships upstream AGENTS.md files as skill payload, not directory instructions.
    tracked = [f for f in tracked_files() if not f.startswith("skills/vendor/")]
    agents = {os.path.dirname(f) for f in tracked if os.path.basename(f) == "AGENTS.md"}
    claudes = {os.path.dirname(f) for f in tracked if os.path.basename(f) == "CLAUDE.md"}

    for d in sorted(agents | claudes):
        claude, agent = os.path.join(d, "CLAUDE.md"), os.path.join(d, "AGENTS.md")
        if d not in agents:
            warnings.append(Warn("agents-sync", claude, 1,
                                 f"no AGENTS.md beside it - run: git mv {claude} {agent} && "
                                 f"ln -s AGENTS.md {claude}"))
        elif not os.path.islink(rp(claude)) or os.readlink(rp(claude)) != "AGENTS.md":
            warnings.append(Warn("agents-sync", claude, 1,
                                 f"should be a symlink to the AGENTS.md beside it - run: "
                                 f"ln -sf AGENTS.md {claude}"))

    for f in tracked:
        if os.path.basename(f) in OTHER_INSTRUCTION_FILES or "/.cursor/rules/" in f"/{f}":
            if not (os.path.islink(rp(f)) and os.path.basename(os.path.realpath(rp(f))) == "AGENTS.md"):
                warnings.append(Warn("agents-sync", f, 1,
                                     "a second instruction file - fold it into AGENTS.md, or make "
                                     "it a symlink to AGENTS.md"))

    index = read("AGENTS.md") if os.path.isfile(rp("AGENTS.md")) else ""
    if os.path.isdir(rp(RULES_DIR)):
        for name in sorted(os.listdir(rp(RULES_DIR))):
            if name.endswith(".md") and f"`{name}`" not in index and f"{RULES_DIR}/{name}" not in index:
                warnings.append(Warn("agents-sync", f"{RULES_DIR}/{name}", 1,
                                     "not named in AGENTS.md's rule index - a harness that does not "
                                     "auto-load .claude/rules never finds it"))

    budget = codex_budget()
    for d in sorted(agents):
        chain = [a for a in agents if a in ("", d) or d.startswith(a + "/")]
        total = sum(os.path.getsize(rp(a, "AGENTS.md")) for a in chain)
        if total > budget:
            warnings.append(Warn("agents-sync", os.path.join(d, "AGENTS.md"), 1,
                                 f"the AGENTS.md files from the root to here total {total} bytes; "
                                 f"Codex reads {budget} and silently drops the rest"))
    return warnings


# ------------------------------------------------------------------------- check 3


def check_skill_symlinks():
    warnings = []
    canonical = {}  # skill name -> content hash of skills/<name>/SKILL.md
    if os.path.isdir(rp("skills")):
        for name in os.listdir(rp("skills")):
            skill_md = rp("skills", name, "SKILL.md")
            if os.path.isfile(skill_md):
                canonical[name] = read(os.path.relpath(skill_md, REPO))

    for mirror in (".claude/skills", ".agents/skills"):
        base = rp(mirror)
        if not os.path.isdir(base):
            continue
        for name in os.listdir(base):
            entry = os.path.join(base, name)
            rel = f"{mirror}/{name}"
            if name not in canonical:
                continue  # mirror-only skill (legitimately real); not "expected symlink"
            if not os.path.islink(entry):
                warnings.append(Warn("skill-symlinks", rel, 1,
                                     f"expected a symlink into skills/{name}, found a real file/dir"))
                continue
            inner = os.path.join(entry, "SKILL.md")
            if os.path.isfile(inner):
                content = open(inner, encoding="utf-8").read()
                if content != canonical[name]:
                    warnings.append(Warn("skill-symlinks", rel, 1,
                                         f"SKILL.md content diverges from skills/{name}/SKILL.md"))

    # Claude Code discovers skills only under .claude/skills, Codex only under .agents/skills, so
    # every skill needs both entries. An entry without a SKILL.md (skills/agents holds subagent
    # definitions) is not a skill.
    harnesses = {".claude/skills": "Claude Code", ".agents/skills": "Codex"}
    names = {n for m in harnesses if os.path.isdir(rp(m)) for n in os.listdir(rp(m))
             if os.path.isfile(rp(m, n, "SKILL.md"))}
    for name in sorted(names):
        claude, codex = rp(".claude/skills", name), rp(".agents/skills", name)
        for mirror, path, other_mirror, other in ((".claude/skills", claude, ".agents/skills", codex),
                                                  (".agents/skills", codex, ".claude/skills", claude)):
            if not os.path.lexists(path):
                link = os.readlink(other) if os.path.islink(other) else f"../../{other_mirror}/{name}"
                warnings.append(Warn("skill-symlinks", f"{mirror}/{name}", 1,
                                     f"missing, so {harnesses[mirror]} never sees the skill - "
                                     f"run: ln -s {link} {mirror}/{name}"))
        if os.path.lexists(claude) and os.path.lexists(codex) and \
                os.path.realpath(claude) != os.path.realpath(codex):
            warnings.append(Warn("skill-symlinks", f".agents/skills/{name}", 1,
                                 f"resolves elsewhere than .claude/skills/{name}"))
    return warnings


def check_plugin_skills():
    manifest = "skills/.claude-plugin/plugin.json"
    declared = set(json.loads(read(manifest)).get("skills", []))
    root = pathlib.Path(rp("skills"))
    # Top-level skills are listed individually. One directory entry loads all vendored skills.
    required = {f"./{path.parent.name}" for path in root.glob("*/SKILL.md")}
    if any((root / "vendor").glob("*/SKILL.md")):
        required.add("./vendor")
    warnings = [Warn("skill-discovery", manifest, 1, f"add {path} so the installed plugin exposes its skills")
                for path in sorted(required - declared)]
    for path in sorted(declared - required):
        warnings.append(Warn("skill-discovery", manifest, 1, f"remove stale skill directory {path}"))
    return warnings


# ------------------------------------------------------------------------- check 4


def check_doc_size():
    warnings = []
    budgets = {"AGENTS.md": 200, "ARCHITECTURE.md": 300}
    for path, limit in budgets.items():
        if os.path.exists(rp(path)):
            n = len(read_lines(path))
            if n > limit:
                warnings.append(Warn("doc-size", path, 1, f"{n} lines exceeds budget of {limit}"))
    if os.path.isdir(rp(RULES_DIR)):
        for name in sorted(os.listdir(rp(RULES_DIR))):
            if name.endswith(".md"):
                rel = f"{RULES_DIR}/{name}"
                n = len(read_lines(rel))
                if n > 100:
                    warnings.append(Warn("doc-size", rel, 1, f"{n} lines exceeds rule budget of 100"))
    return warnings


# ------------------------------------------------------------------------- check 5


def parse_rule_paths(text):
    if not text.startswith("---"):
        return []
    end = text.find("\n---", 3)
    if end == -1:
        return []
    front = text[3:end]
    match = re.search(r"^paths:\s*(.+)$", front, re.M)
    if match is None:
        return []
    value = match.group(1).strip()
    if value.startswith("["):
        value = value.strip("[]")
    # Multiple globs may be comma-separated in one scalar; but a comma inside
    # `{ts,tsx}` must not split. split_top_commas handles both.
    return [g.strip("'\"") for g in split_top_commas(value) if g.strip("'\"")]


def check_rule_globs():
    warnings = []
    if not os.path.isdir(rp(RULES_DIR)):
        return warnings
    for name in sorted(os.listdir(rp(RULES_DIR))):
        if not name.endswith(".md"):
            continue
        rel = f"{RULES_DIR}/{name}"
        for glob_pattern in parse_rule_paths(read(rel)):
            if glob_pattern.startswith(EPHEMERAL_PREFIXES):
                continue  # e.g. ingestion/.../generated/** is gitignored (empty in a fresh checkout)
            if not glob_has_match(glob_pattern):
                warnings.append(Warn("rule-globs", rel, 1,
                                     f"paths: glob matches zero files: `{glob_pattern}`"))
    return warnings


# ---------------------------------------------------------------- check 7 (baseline)


PLAYWRIGHT_BASELINE = ".github/playwright/timing-baseline.json"
PLAYWRIGHT_E2E_ROOT = "openmetadata-ui/src/main/resources/ui/playwright/e2e"
# Match `test(...` calls in a spec file — but NOT `test.describe(`, `test.step(`,
# `test.beforeAll(`, `test.only(`, `test.skip(`, etc. `test.only(` and `test.fixme(`
# should not appear in merged code either, but a `test.skip(` is a valid signal
# that the case is still intentionally disabled, so it is treated as *not live*.
_LIVE_TEST_CALL = re.compile(r"(?<![A-Za-z_.])test\s*\(")


def _spec_has_live_tests(path):
    try:
        text = read(path)
    except (FileNotFoundError, IsADirectoryError):
        return None
    return len(_LIVE_TEST_CALL.findall(text))


def check_baseline_freshness():
    warnings = []
    baseline_path = rp(PLAYWRIGHT_BASELINE)
    if not os.path.exists(baseline_path):
        return warnings
    try:
        payload = json.loads(read(PLAYWRIGHT_BASELINE))
    except json.JSONDecodeError:
        return warnings
    by_file = {}
    for entry in payload.get("tests", []):
        by_file.setdefault(entry.get("file", ""), []).append(entry)
    for file, entries in sorted(by_file.items()):
        if not file:
            continue
        if not all(
            e.get("outcome") == "skipped" and e.get("durationMs", 0) == 0
            for e in entries
        ):
            continue
        spec_rel = f"{PLAYWRIGHT_E2E_ROOT}/{file}"
        live = _spec_has_live_tests(spec_rel)
        if not live:
            continue  # spec is truly skipped end-to-end, or missing (renamed)
        warnings.append(
            Warn(
                "baseline-freshness",
                PLAYWRIGHT_BASELINE,
                1,
                (
                    f"{file}: baseline records {len(entries)} skipped entries with 0 ms "
                    f"but the spec has {live} live `test(...)` call(s). Refresh the baseline "
                    "(seed observed durations, or wait for the next full-run capture) — "
                    "otherwise the planner will pack the re-enabled suite onto one shard "
                    "and the shard will time out on the merge queue (see #30812)."
                ),
            )
        )
    return warnings


# ------------------------------------------------------------------------- check 6


def check_generated_fresh():
    warnings = []
    generators = ("scripts/generate_entity_index.py", "scripts/generate_api_reference.py")
    if not all(os.path.exists(rp(g)) for g in generators):
        return warnings
    for gen in generators:
        subprocess.run([sys.executable, rp(gen)], cwd=REPO,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)
    diff = subprocess.run(["git", "diff", "--name-only", "--", "docs/generated"],
                          cwd=REPO, capture_output=True, text=True, check=False)
    for path in diff.stdout.split():
        warnings.append(Warn("generated-fresh", path, 1,
                             "out of date with its source — run `make generate-reference-docs` and commit"))
    return warnings


# ------------------------------------------------------------------------- check 8

JAVA_IMPACT_MAP = ".github/java-tests/impact-map.json"
JAVA_PLANNER = ".github/scripts/plan_local_java_tests.py"


def check_java_impact_map():
    """ITs run only in the merge queue, so the pre-PR run is the last chance to catch a
    break. An IT no impact-map area owns is never selected; an unowned production file makes
    every change to it run the full suite."""
    if not (os.path.exists(rp(JAVA_IMPACT_MAP)) and os.path.exists(rp(JAVA_PLANNER))):
        return []
    spec = importlib.util.spec_from_file_location("plan_local_java_tests", rp(JAVA_PLANNER))
    planner = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = planner
    spec.loader.exec_module(planner)
    impact_map = json.loads(read(JAVA_IMPACT_MAP))
    try:
        problems = planner.audit_impact_map(planner.Repo(pathlib.Path(REPO), impact_map), impact_map)
    except SystemExit as exc:  # the planner exits on a map/pom mismatch; main() catches only Exception
        problems = [str(exc)]
    return [Warn("java-impact-map", JAVA_IMPACT_MAP, 1, problem) for problem in problems]


# ------------------------------------------------------------------------- check 9

DECISION_RECORDS = "scripts/harness/check_decision_records.py"


def check_decision_records():
    spec = importlib.util.spec_from_file_location("check_decision_records", rp(DECISION_RECORDS))
    guard = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(guard)
    return [Warn("decision-records", file, line, message)
            for file, line, message in guard.check(pathlib.Path(REPO))]


# ------------------------------------------------------------------------- check 10

ONTOLOGY_PACKS_GENERATOR = "scripts/ontology-packs/generate.py"


def check_ontology_packs():
    if not os.path.exists(rp(ONTOLOGY_PACKS_GENERATOR)):
        return []
    result = subprocess.run([sys.executable, "-I", rp(ONTOLOGY_PACKS_GENERATOR), "--check"],
                            cwd=REPO, capture_output=True, text=True, check=False)
    if result.returncode == 0:
        return []
    return [Warn("ontology-packs", line.split(" ")[0], 1, line)
            for line in (result.stdout + result.stderr).splitlines() if line.strip()]


# ------------------------------------------------------------------------- check 12

RULE_ALIGNMENT = "scripts/harness/check_rule_alignment.py"


def check_rule_alignment():
    spec = importlib.util.spec_from_file_location("check_rule_alignment", rp(RULE_ALIGNMENT))
    guard = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(guard)
    return [Warn("rule-alignment", file, line, message)
            for file, line, message in guard.check(pathlib.Path(REPO))]


# ------------------------------------------------------------------------------ main


CHECKS = [
    check_dead_references,
    check_agents_sync,
    check_skill_symlinks,
    check_doc_size,
    check_rule_globs,
    check_generated_fresh,
    check_baseline_freshness,
    check_java_impact_map,
    check_decision_records,
    check_ontology_packs,
    check_plugin_skills,
    check_rule_alignment,
]


def main():
    strict = "--strict" in sys.argv
    all_warnings = []
    for check in CHECKS:
        try:
            all_warnings.extend(check())
        except Exception as exc:  # a broken check must not crash the whole run
            print(f"::warning::harness check {check.__name__} errored: {exc}")

    for warn in all_warnings:
        print(f"::warning file={warn.file},line={warn.line}::[{warn.check}] {warn.message}")

    print("\n=== harness-integrity summary ===")
    if not all_warnings:
        print("no warnings — all checks clean")
    else:
        by_check = {}
        for warn in all_warnings:
            by_check.setdefault(warn.check, []).append(warn)
        for check in sorted(by_check):
            print(f"\n{check} ({len(by_check[check])}):")
            for warn in by_check[check]:
                print(f"  {warn.file}:{warn.line}  {warn.message}")
        print(f"\ntotal: {len(all_warnings)} warning(s)")

    sys.exit(1 if (strict and all_warnings) else 0)


if __name__ == "__main__":
    main()
