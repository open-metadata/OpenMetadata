---
name: test-plan
description: Use before writing any Java test. Lists the behaviours the change adds or alters, finds the tests that already prove each one, picks the lowest kind and the IT package for the rest, and writes the Test plan section of the PR body. Tests are written only from this plan.
user-invocable: true
---

# Test plan

Rules: `.claude/rules/java-tests.md` (kinds, U1 to U5, E1 to E11) and `.claude/rules/java-it.md`
(what an IT is, R1 to R9, I1 to I10).

1. List the behaviours. Read the diff (`git diff origin/main...HEAD`). Write one sentence for each
   behaviour the change adds or alters. A refactor that changes no behaviour has none; say so.
2. Find the tests that already prove each behaviour: unit tests in the owning module, ITs in the
   area's IT package and in the legacy `org.openmetadata.it.tests`, and `BaseEntityIT` for generic
   entity behaviour.
3. For each behaviour not yet proven, choose the kind with E2 and the kinds table. An IT must
   be one ("What an IT is" in `java-it.md`). Its package is the `itPackage` of the area in
   `.github/java-tests/impact-map.json` that owns the code under test (I9). It runs concurrently,
   on its own data, with scoped assertions (R3, R4); it is serial only when its subject is
   server-wide (I5, interim).
4. For each new test, write: name, kind, package, the behaviour, and what it adds that no existing
   test gives (E5). For an IT, add data size and expected time (E10).
5. For a bug fix, plan exactly one regression test at the lowest kind that fails on `main` (E6).
6. List the existing tests the new ones make redundant; delete them in the same PR (E5).
7. Write the plan into the PR body under "Test plan":
   | Behaviour | Existing test | New test | Kind | Package | Why this kind | What it adds | Cost |
8. Write only the tests in the plan, without changing production code to make them possible (U5).
   Then run the pr-checklist skill.
