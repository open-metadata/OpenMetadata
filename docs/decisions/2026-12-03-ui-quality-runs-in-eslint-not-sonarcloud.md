# UI code quality runs in ESLint with a suppression baseline, and UI coverage is a trend, not SonarCloud

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** chirag-madlani
- **Guard:** `ui / lint` (ESLint with `eslint-suppressions.json`); `scripts/coverage-trend.test.mjs`
- **Related:** #39558; open-metadata/openmetadata-collate#8350; #39535, #39536 (closed);
  ADR:2026-11-10-pr-jobs-never-receive-credentials;
  ADR:2026-11-25-ui-sonar-coverage-is-jest-plus-the-browser-suite-from-one-nightly-run (superseded);
  ADR:2026-11-26-ui-jest-runs-sharded-without-coverage-before-main (amended, v3)

## Context
After PR Sonar scans were removed (ADR:2026-11-10-pr-jobs-never-receive-credentials), the UI
SonarCloud analysis ran only nightly on `main`, and nothing read it: no gate or required check used
it. From 2026-10-09 it failed every night, because the JS/TS analysis ran out of its 4 GB Node heap.
Even so, it cost about 63 runner-minutes a night to re-run the Jest and browser suites with coverage
before scanning.

## Decision
1. Sonar's UI rules run in ESLint: `eslint-plugin-sonarjs`, plus the `eslint-plugin-unicorn` rules
   Sonar's analyzer runs itself (S7773, S7761, S7776). A rule with a legacy backlog is `error`, with
   its existing violations recorded in `eslint-suppressions.json`, so only new violations fail.
2. A rule that autofixes is enabled only after its fixable backlog is fixed tree-wide. `eslint --fix`
   rewrites suppressed violations too, so `ui / lint` would fail every PR that touches a baselined file.
3. Type-aware rules (`no-floating-promises`, `no-deprecated`, `no-alphabetical-sort`,
   `prefer-read-only-props`, …) are not enabled until the cost of typed linting in CI is measured.
   `no-alphabetical-sort` and `prefer-read-only-props` report nothing without type information.
4. UI coverage is published as a trend by `ui-coverage-trend.yml`. It reports line coverage per layer
   and combined, and is never gated.
5. The UI is not analysed by SonarCloud. The Java and Python analyses are unaffected.

## Consequences
We give up Sonar's duplication percentage, its security-hotspot review and its dashboard. Revisit if
a gate on new-code coverage or duplication is wanted, which ESLint cannot express per added line.
