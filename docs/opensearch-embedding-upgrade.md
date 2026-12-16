# Upgrading OpenSearch entity indexes for Semantic Search

After upgrading all writers, run Semantic Search validation (`GET /api/v1/system/status`, the
"Semantic Search" step). It retries missing field mappings using the initialized provider's
dimension. Follow the result for each listed index.

- **Repairable in place.** Check the server warning for the concrete index, correct the mapping
  rejection or cluster access problem, then rerun Semantic Search validation. Existing documents
  and aliases stay in place.
- **Needs a recreate reindex.** Run the Search Indexing application once for the affected entities
  with Semantic Search enabled and the provider available. The application builds a replacement
  generation and promotes it. This is required even for empty indexes created without
  `index.knn=true`, because that setting is final from k-NN 2.19. A float field or a vector with a
  different dimension also requires replacement.
- **Could not inspect.** Restore access to the cluster and rerun validation before deciding
  whether to recreate anything.

Check plugin support before recreating. The k-NN plugin first supports
`index.knn.derived_source.enabled` in 2.19. With 2.18 or earlier, or without k-NN, OpenSearch may
reject vector settings. In that case creation retries once without them for ordinary search.
Install compatible k-NN support before reindexing. Templates stored by that fallback are marked
`_meta.vector_settings: rejected` and a restart keeps them; the Search Indexing application rewrites
them.

Run validation again after promotion. A successful check does not establish historical vector
coverage. Rebuild historical embeddings separately when needed, including after changing models
without changing dimensions.
