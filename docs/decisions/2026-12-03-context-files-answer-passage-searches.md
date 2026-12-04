# Context files answer passage searches from their extracted text

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** OpenMetadata and Collate maintainers
- **Guard:** `ContextFileBodyTextContributorTest`, `EmbeddedEntityTypesConsistencyTest`,
  `VectorDocBuilderChunkTest`, `ContextFilePassageServiceTest`, `ContextFileResourceTest`,
  `DriveFileUploadIT`, `ContextFileIT`
- **Related:** ADR:2026-10-30-context-file-metadata-edits-preserve-content,
  ADR:2026-11-26-mcp-article-passages-match-indexed-chunks

## Context

Document memories summarize their sources. Agents need to find the original wording, including
text beyond the 200,000-character copy on the drive file.

## Decision

- Embed files like pages. `TextChunkManager` splits the canonical text from the current snapshot
  or, if absent, the stored copy. Files join `dataAssetEmbeddings` and appear in semantic and
  hybrid search subject to file visibility.
- Copy the file's share config onto each chunk. Sharing changes refresh those fields without
  recalculating the embeddings.
- `GET /v1/contextCenter/drive/files/{id}/passages` runs KNN over the file's chunks as the caller.
  Return ranked hits whose indexed text matches the current chunk. Search returns 503 when
  embeddings are disabled or the vector service is absent.
- `GET /v1/contextCenter/drive/files/{id}/passages/{index}` reads the current chunk by its
  zero-based index and works without embeddings.

## Consequences

Existing files get chunks on the next reindex with embeddings. As with pages,
`TextChunkManager` drops whitespace-free runs of 600 characters or more, so unspaced Chinese
and Japanese text can lose chunks.
