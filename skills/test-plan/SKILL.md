---
name: test-plan
description: Use before writing any Java test. Lists the behaviours the change adds or alters, finds the tests that already prove each one, picks the lowest kind and the IT package for the rest, and writes the Test plan section of the PR body. Tests are written only from this plan.
user-invocable: true
---

# Test plan

Rules: `.claude/rules/java-tests.md` (E1 to E13, U1 to U5, I13 to I20) and
`.claude/rules/java-it.md` (R1 to R9, R2a to R2c, I1 to I12, I21, I22). Triage patterns P0 to P17:
`openmetadata-integration-tests/IT_PLAYBOOK.md`.

1. List the behaviours. Read the diff (`git diff origin/main...HEAD`). Write one sentence for each
   behaviour the change adds or alters. A refactor that changes no behaviour has none; say so.
2. Find the tests that already prove each behaviour: unit tests in the owning module, ITs in the
   area's IT package and in the legacy `org.openmetadata.it.tests`, and `BaseEntityIT` for generic
   entity behaviour.
3. For each behaviour not yet proven, choose the kind with E2. An IT must
   be one (R2, I12). Its package is the `itPackage` of the area in
   `.github/java-tests/impact-map.json` that owns the code under test (I9). It runs concurrently,
   on its own data, with scoped assertions (R3, R4); it is serial only when its subject is
   server-wide (I5, interim).
4. For each new test, write: name, kind, package, the behaviour, and what it adds that no existing
   test gives (E5). For an IT, add data size and expected time (E10).
5. For a bug fix, plan exactly one regression test at the lowest kind that fails on `main` (E6).
6. List the existing tests the new ones make redundant; delete them in the same PR (E5).
7. Write the plan into the PR body under "Test plan":
   | Behaviour | Existing test | New test | Kind | Package | Why this kind | What it adds | Cost |
8. Write only the tests in the plan, without changing production code to make them possible (U5),
   in the shapes below. Then run the pr-checklist skill.

## Writing the test

- Parameterized cases (E12). A case with more than one value is a record from a `@MethodSource`,
  so the display name and each field read as the case; a closed set of values is an `@EnumSource`,
  not a `@CsvSource` of strings. Before adding a case to an IT, multiply its data and time (E10).
- Waits (I7). Keep the timeout and the poll in constants of the class and put the id in the alias:
  `await("task " + id + " is closed").atMost(TIMEOUT).pollInterval(POLL).until(() -> ...)`.
  Choose the poll for how fast the condition can change (seconds for a workflow run or a
  reindex), not Awaitility's 100 ms default. To prove that something does not happen, first wait
  for the change you did cause, then hold a `during(...)` window whose alias names what must stay
  ("task stays open").
- Seeded row (R2a, E13). The comment above the insert says why no API produces the row and what
  ends the test (the migration or the code removal); insert before the first API read of that id.
- Store test (R2b). Clone only the tables it needs: MySQL `CREATE TABLE ... LIKE`, PostgreSQL
  `CREATE TABLE ... (LIKE ... INCLUDING ALL)`. The clone copies columns, keys and indexes, not
  foreign keys, seeded rows, views or functions; recreate what the store depends on.
- Setup (I11). `@BeforeAll` holds what every method only reads (clients, a service tree no test
  edits). Anything a test patches, deletes or fills is made in `@BeforeEach` or the test itself.
