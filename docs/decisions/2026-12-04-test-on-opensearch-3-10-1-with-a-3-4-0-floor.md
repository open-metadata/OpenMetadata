# Test and develop on OpenSearch 3.10.1 while the supported floor stays 3.4.0

- **Status:** Accepted
- **Revisions:** v1 2026-12-04 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `SearchTestImagesTest` (pinned image and vendored `analysis-ik` archive stay in step); reviewer for the floor and the operator requirement
- **Related:** https://github.com/open-metadata/OpenMetadata/issues/39847; https://github.com/open-metadata/OpenMetadata/pull/39848; https://github.com/open-metadata/OpenMetadata/pull/38455

## Context

The server ships the `opensearch-java` 3.11.0 client, and users are moving their clusters to
OpenSearch 3.10.x to clear vulnerabilities. Test containers and development Compose files still
ran 3.4.0, so CI didn't exercise the version people deploy. Two server changes since 3.4.0 affect
OpenMetadata:

- OpenSearch 3.8 removed the default `own_index` role mapping (opensearch-project/security#6147).
  That mapping gave every user `cluster_composite_ops`: `_bulk`, alias changes, `reindex`, `mget`,
  `msearch` and scroll.
- OpenSearch 3.10 rejects a `_score` ascending sort on a native `hybrid` query
  (opensearch-project/neural-search#2046).

## Decision

- Every OpenSearch test container and every development and quickstart Compose file pins the same
  exact version, initially `opensearchproject/opensearch:3.10.1`. The vendored `analysis-ik` archive
  matches that version. A later bump moves all of them, and Collate's test images, together.
- The minimum supported OpenSearch version stays **3.4.0** (OpenSearch 3.0 through 3.3 break staged
  ranking). Tests run on the pinned version only. Nothing in CI runs the floor.
- An OpenSearch user restricted to an index prefix, on a cluster created on 3.8 or later, needs
  `cluster_composite_ops` among its role's cluster permissions. Without it every search write is
  rejected with 403. A cluster upgraded in place keeps the old mapping and isn't affected. It doesn't
  need `indices:data/read/scroll/clear`: OpenMetadata never clears a scroll, and on a shared cluster
  that permission would let one user clear every user's scrolls.
- OpenMetadata sends no native `hybrid` query. If one is added, it must not sort by `_score`
  ascending, because 3.10 rejects that request.

## Consequences

The tested version and the version users deploy stay the same, at the cost of moving every pin and
re-vendoring `analysis-ik` on each bump. Because no test runs the 3.4.0 floor, raising the floor or
relying on a feature newer than 3.4.0 needs a deliberate check against that version. Deployment
docs carry the cluster-permission requirement for prefix-scoped users.
