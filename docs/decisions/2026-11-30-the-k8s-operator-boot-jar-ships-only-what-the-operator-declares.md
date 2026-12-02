# The k8s operator's boot jar ships only what the operator declares at compile or runtime scope

- **Status:** Accepted
- **Revisions:** v1 2026-11-30 (initial)
- **Deciders:** Adrià Manero
- **Guard:** two steps of `.github/actions/java-k8s-operator-tests` run on the boot jar:
  `jdeps --missing-deps` for every class the operator's own code names, and `BootJarSmokeCheck`
  for what it reaches through other libraries or `ServiceLoader` (the fabric8 HTTP client, the
  Kubernetes Java client, Logback and `logback.xml`, Prometheus, cron-utils). Reviewer for
  anything new beyond those
- **Related:** #38753

## Context

The operator image runs `openmetadata-k8s-operator-<version>-boot.jar`. Spring Boot's Maven plugin
built that jar, and its repackage step bundles `provided` dependencies too. The operator declared
`openmetadata-service` as `provided`, so the jar carried the whole server and its dependency tree:
394 MB and about 600 libraries, for an operator that needs about 130. Three things the operator
uses at runtime came only through that tree: `PipelineStatusType` from the spec, the official
Kubernetes Java client, and the server's `logback.xml`. Nothing said so in the pom.

## Decision

- The operator declares everything it runs with at compile or runtime scope. It depends on
  `openmetadata-spec`, not `openmetadata-service`, and has its own `logback.xml`.
- `maven-shade-plugin` builds the boot jar. It leaves `provided` dependencies out, merges
  `META-INF/services` files, and attaches the jar with the `boot` classifier, so the Dockerfile,
  the Makefile and the release workflow keep their file name.
- `-DskipBootJar=true` skips the boot jar in builds that only run tests.

## Consequences

- The jar is 84 MB and holds the operator's own dependency tree, which is all a vulnerability scan
  of the image now sees.
- A class used only through a `provided` dependency builds and then fails at runtime with
  `NoClassDefFoundError`, possibly only when its code path first runs. Runtime dependencies stay at
  compile or runtime scope.
- Library versions come from the operator's own tree. A change to `openmetadata-service`'s
  dependencies no longer moves them.
