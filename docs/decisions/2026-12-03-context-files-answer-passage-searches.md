# Context files answer passage searches from their extracted text

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial) · v2 2026-12-09 (unspaced text chunking)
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
  embeddings are disabled, the vector service is absent, or the query embedding or chunk search
  fails.
- `GET /v1/contextCenter/drive/files/{id}/passages/{index}` reads the current chunk by its
  zero-based index and works without embeddings.

## Consequences

Existing files get chunks on the next reindex with embeddings.

### Known limits

- **Unspaced text.** Because `TextChunkManager` allows up to 380 whitespace-separated words per
  chunk, unspaced text such as Chinese or Japanese can produce oversized chunks that Bedrock
  truncates to the first 2,048 to 16,384 characters, depending on the model. The chunker also
  drops runs of 600 or more characters without whitespace, and both issues should be fixed in
  the chunker that files and pages share. See the [v2 amendment](#amendment-v2).
- **KNN only.** Passage search has no lexical ranking, so an exact code or identifier can rank
  below a paraphrase.
- **No line breaks.** The chunker joins words with single spaces, so passages lose their line breaks.

## Amendment v2

ADR:2026-12-09-unspaced-scripts-are-chunked-by-character fixes oversized chunks and dropped runs
for Han, Hiragana, Katakana, Thai, Lao, Khmer, and Myanmar. The chunker still deliberately drops
groups of 600 or more UTF-16 code units that contain none of those scripts, such as base64 runs.
