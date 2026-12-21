# Unspaced scripts are chunked by grapheme

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** OpenMetadata Search maintainers
- **Guard:** `TextChunkManagerTest`, `VectorDocBuilderTest`, `EmbeddingEnricherTest`, and
  `PageBodyTextContributorTest` cover chunk boundaries, selective fingerprint changes,
  reindex reuse, and passage matching.
- **Related:** open-metadata/openmetadata-collate#9331,
  ADR:2026-11-26-mcp-article-passages-match-indexed-chunks

## Context

Counting each whitespace-delimited run as one word produced oversized chunks for unspaced
languages. The embedding provider truncated some chunks. The blob guard dropped any unspaced
paragraph of 600 or more UTF-16 code units.

## Decision

- Close a chunk after 380 units. Han, Hiragana, Katakana, Thai, Lao, Khmer, and Myanmar commonly
  omit spaces between words. Each grapheme containing a character from those scripts counts as
  one unit. Each retained group of consecutive other graphemes within a run also counts as one unit.
- Keep the existing Java `\s+` separator. Split runs at grapheme boundaries and preserve the
  characters within each chunk without inserting spaces inside a run. Apply omissions to the
  emitted text after determining the boundaries, using the original source offsets.
- Drop groups of 600 or more UTF-16 code units that contain none of the seven scripts. This applies
  to standalone runs and to groups within mixed runs. Dropped groups count as zero units, and the
  surrounding text within a run stays contiguous.
- Compare the previous and current chunk lists for body and semantic text containing those
  scripts. Salt the entity fingerprint only when either list changes. The same fingerprint rule
  applies to live writes, reindex, staged rebuilds, and ontology releases.

## Consequences

CJK and Thai documents affected by the new boundaries get more chunks and embedding calls.
This rollout triggers re-embedding only for documents whose chunk lists change, on their
next reindex or edit. A recreate reindex can reuse stored embeddings for the rest of the catalog.

The writer and page reader use the same chunker. Deploy them together as required by
ADR:2026-11-26-mcp-article-passages-match-indexed-chunks. Until an affected article is reindexed
or edited, the reader matches hits using the same rules as for an edited article. If no stored
hit matches, MCP returns the cleaned article and AI context uses the cleaned structural preview.

Context Center file passage search (ADR:2026-12-03-context-files-answer-passage-searches) drops
stale hits the same way. Until an affected file is reindexed, search returns no passages for that
file, and reading a passage by index already returns the new chunks.

Punctuation adjacent to a dropped group with no intervening space is dropped with the group.
For example, a `。` immediately before an inline data URI is dropped, and the words on both sides
are kept.
