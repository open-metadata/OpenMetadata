# Integration-test lanes run offline from a bundle the build job verifies

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** Adrià Manero
- **Guard:** `test_unified_backend_workflow_builds_it_runtime_once_and_gates_on_unit_tests`, `test_it_build_checks_offline_every_profile_the_workflow_runs` and `test_every_ci_maven_call_uses_the_ci_settings` in `.github/scripts/tests/test_ci_speed_java_and_cache.py`; the offline check in `.github/actions/java-integration-build/action.yml`
- **Related:** https://github.com/open-metadata/OpenMetadata/issues/34348, ADR:2026-11-24-backend-ci-gates-integration-lanes-behind-unit-tests-and-builds-once, ADR:2026-11-24-ci-caches-live-in-ghcr-with-actions-cache-fallback

## Context
Every merge-queue entry runs 14 integration-test lanes, and each lane resolved Maven artifacts
from Maven Central on its own. Central throttles shared CI egress with HTTP 429, so a lane could
die before running a test and take a healthy PR out of the queue (32 times between 12 August and
30 September). The lanes always reached Central because failsafe fetches its JUnit provider only
when it launches tests, which the build job (`-DskipITs`) never does, and because the shared
`Linux-maven-<pom hash>` cache is written first by jobs that never build the integration-test
module. Sonatype's guidance is not to retry harder but to stop downloading from ephemeral
machines.

## Decision
- The integration-test build job is the only integration-test job that reaches a Maven
  repository. After the build it runs each database profile's lane lifecycle with no test
  selected, which fetches failsafe's provider, and bundles its whole local Maven repository
  (`maven-repository.tar.zst`) for the lanes.
- Before uploading, the build job unpacks the bundle into an empty directory and runs each
  database profile the workflow runs `--offline` against it. A gap fails the build job, naming the
  profile, instead of failing lanes at random. One lane per profile is enough: the lane profiles
  change which test classes run, never a plugin or a dependency.
- The lanes restore no Maven cache. They unpack the bundle into an empty `~/.m2/repository` and
  run Maven `--offline`.
- Every CI job that runs Maven uses `.github/maven/ci-settings.xml` through the
  `maven-ci-settings` action, which `hydrate-maven-cache` and `setup-openmetadata-test-environment`
  call for their jobs: Google's mirror of Central first, Central as the fallback for artifacts the
  mirror has not synced yet. These calls fail on a checksum mismatch (`--strict-checksums`),
  because the mirror is a third party, and retry 429 and 5xx answers with backoff. So a throttled
  Central cannot fail unit tests, checkstyle or the image build either, and those gate the lanes.
  The GHCR cache image uses the same settings. Developers' builds are not affected.
- The one exception is `publish-maven-package.yml`: it deploys with the credentials `setup-java`
  writes to `~/.m2/settings.xml`, which `-s` would replace.
- Maven records which repository each artifact came from, and trusts an artifact only for a build
  that lists that repository: a job without these settings re-downloads every file a job with
  them saved. So CI records the origin in `_ci.repositories` instead of `_remote.repositories`,
  and a file whose origin a build cannot read counts as installed locally. Caches stay usable by
  any job, including release branches, which restore `main`'s Maven cache by prefix.
- Each caller's `profiles` input to the build action lists exactly the `maven_profile` values
  of its `it-*` jobs.
- The lanes get no `packages` permission: they pull no cache image.

## Consequences
A Maven Central outage or throttle can only fail the one build job per entry, and only for
artifacts missing from both the restored cache and Google's mirror. The bundle carries the whole
repository (about 0.8 GB before compression), which is about what each lane used to restore from
the Actions cache or the GHCR image. A new database profile must be added to the build job's
`profiles` input, or the guard test fails; a new lane needs nothing. Revisit if the bundle grows enough to slow the lanes, or
if CI gains a repository manager that all jobs can reach.
