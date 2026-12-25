# CI installs Amazon Corretto

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial)
- **Deciders:** @harshach
- **Guard:** `reviewer`
- **Related:** ADR:2026-11-18-shipped-jvm-images-run-on-corretto

## Context
On 2026-12-24 Adoptium took `api.adoptium.net` offline while it investigated a security incident.
`actions/setup-java` resolves `distribution: temurin` through that API, so jobs that install a JDK
fail before compiling anything. Adoptium gave no restoration date.

## Decision
- Workflows and composite actions that call `actions/setup-java` use `distribution: corretto`.
- The `java` value in `.github/scripts/playwright_cache_fingerprint.py` names the distribution CI
  builds with, and changes with it.
- Dockerfiles based on `eclipse-temurin` images are outside this decision. They are pulled from a
  container registry, not through the API.

## Consequences
- CI and the shipped images use the same JDK vendor.
- CI depends on Corretto's download index and CDN instead of Adoptium's.
- Java processes in CI trust Corretto's CA list instead of Temurin's.
