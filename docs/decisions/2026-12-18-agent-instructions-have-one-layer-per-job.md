# Agent instructions have one layer per job, and each rule is stated once

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `make harness-check` (doc-size, dead-reference, decision-record and rule-alignment checks), reviewer
- **Related:** ADR:2026-10-09-agents-md-is-the-one-instruction-file, ADR:2026-12-18-its-follow-the-golden-rules

## Context

The repository already has `AGENTS.md`, path-scoped rule files, about 40 skills, `REVIEW.md`,
decision records and harness checks, but no stated contract for which layer holds what. The test
rules showed the drift that causes: rule files over their 100-line budget, rule ids cited but
defined nowhere, an old skill telling reviewers to prefer integration tests against the new rule,
and READMEs restating rules in their own words.

## Decision

| Layer | Holds | Never holds |
|---|---|---|
| `AGENTS.md`, up to 200 lines | the map (which rule file, which skill, when) and cross-cutting hard constraints | topic rules |
| `.claude/rules/*.md`, up to 100 lines | normative statements with ids, each one instruction that can be checked | procedures, long rationale |
| `skills/<name>/SKILL.md` | steps, commands and templates for a named moment | restated rules (it cites ids) |
| `REVIEW.md` | finding, rule id, severity | a rule that exists nowhere else |
| `docs/decisions/` | why a durable choice was made and what it trades off | instructions |
| READMEs and docs | explanation for people, linking rule ids | "must" statements |
| checks (`check_harness.py`, ArchUnit, CI) | mechanical enforcement | prose |

A topic may keep a reference next to its code for the how-to that does not fit a rule file, as
the testing rules do with `openmetadata-integration-tests/IT_PLAYBOOK.md`; it cites rule ids and
states none.

Five rules keep it bounded:
1. Single source: a rule is stated in one place; everything else cites its id.
2. A budget forces a trade: adding a rule to a full file means merging or deleting one, or moving
   rationale out.
3. Evidence to add, an exit to keep: a new rule cites the incident or finding behind it, and a
   temporary rule names the change that ends it.
4. Contradiction sweep: the PR that adds or changes a rule fixes older text that says otherwise.
5. Machine-checked citations: `check_harness.py` warns on a cited rule id that resolves to nothing,
   as it does for `ADR:` citations. Warnings only, like every harness check.

## Consequences

Instructions stay short enough to be read, and a reader knows where to look for a rule, its steps
or its reason. Collate can adopt the same shape with its own `scripts/check_agent_instructions.py`.
