# UI lint runs no type-aware rules, because a pull request's lint reads only the files it changed

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** chirag-madlani
- **Guard:** reviewer
- **Related:** #41760, #39558; ADR:2026-12-03-ui-quality-runs-in-eslint-not-sonarcloud (amended, v2)

## Context
ADR:2026-12-03-ui-quality-runs-in-eslint-not-sonarcloud held back the rules that need the type
checker until their cost was measured. Six were measured on `src/` (6,854 files, 8-core laptop):
`@typescript-eslint/no-floating-promises` (Sonar S9383), `no-deprecated` (S1874),
`prefer-optional-chain`, `prefer-nullish-coalescing`, `prefer-regexp-exec` and `require-await`.

| Run | Without types | With types |
|---|---|---|
| Whole `src/` | 2.7 min, 2.7 GB | 7–15 min, 7–12 GB |
| 30 changed files | 8 s, 0.5 GB | 50 s, 2.8 GB |

Existing violations: `require-await` 4,788, `no-floating-promises` 1,592, `prefer-nullish-coalescing`
1,232, `no-deprecated` 600, `prefer-optional-chain` 29 after autofix, `prefer-regexp-exec` 0 after
autofix.

The cost per changed file was acceptable. What was not: `ui / lint` lints only the files a pull
request changes, and a typed rule's result depends on other files. Marking an export `@deprecated`,
making a function return a Promise, or regenerating a schema that makes a field optional creates
violations in files that import it, which no pull request lints. The next pull request that touches
one of them fails on code it did not write, and the baseline drifts from the code without anyone
seeing it.

## Decision
1. UI lint enables no rule that needs type information (`parserOptions.project` or
   `projectService`). No `error`-level rule reads another file's types or contents, so linting the
   changed files is the whole blocking check. The one exception is
   `openmetadata-imports/no-internal-barrel-imports`, which checks whether an import target is a
   folder `index`: turning `Foo.ts` into `Foo/index.ts` makes its importers fail on their next edit.
   A rule that follows other files' contents stays `warn`, as `no-circular-imports` does; raising
   one to `error` brings back the problem this record avoids.
2. The fixable backlog of `prefer-optional-chain` and `prefer-regexp-exec` was fixed once, as plain
   code changes; nothing keeps it fixed.

## Consequences
Un-awaited promises and uses of deprecated APIs are not caught by lint; review and tests catch them.
`no-floating-promises` is the costly gap, because it finds real bugs (lost errors, a loading state
reset before the request finishes).

To enable typed rules later, the baseline has to follow changes in files no pull request touched.
That needs a scheduled whole-tree typed lint on `main` that refreshes the baseline (as
openmetadata-collate's weekly prune does), with pull requests passing
`--pass-on-unpruned-suppressions`. Linting the importers of changed files too is not enough: a
change to a widely imported module (generated types, core components) reaches thousands of files,
and types also flow through files that do not import the change directly.
