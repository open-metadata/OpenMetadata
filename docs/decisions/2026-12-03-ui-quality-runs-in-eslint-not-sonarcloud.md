# UI code quality runs in ESLint with a suppression baseline, and UI coverage is a trend, not SonarCloud

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial) · v2 2026-12-23 (decision 3: type-aware rules measured, not enabled)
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
   and combined, and is never gated. Its browser figure comes from the `browser-coverage` artifact of
   `ui-browser-tests.yml`, which both workflows must keep agreeing on:
   - uploaded only from a full run (`mode == 'all'`) on `main`, and only when every shard wrote a
     blob, so a partial run is never read as the whole suite;
   - uploaded even when browser tests fail (`reportOnFailure` still writes coverage), so the trend
     does not fall back to an older run without saying so;
   - kept 30 days, so a week with no UI change, which starts no full run, still has a figure.

   The trend names the run its browser figure came from.
5. The UI is not analysed by SonarCloud. The Java and Python analyses are unaffected.

## Consequences
We give up Sonar's duplication percentage, its security-hotspot review and its dashboard. Revisit if
a gate on new-code coverage or duplication is wanted, which ESLint cannot express per added line.

## Amendment
v2 (2026-12-23): decision 3 is closed. The cost of six type-aware rules was measured, and none is
enabled: their results depend on files a pull request's lint does not read
(ADR:2026-12-23-ui-lint-runs-no-type-aware-rules).
