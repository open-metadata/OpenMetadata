# Context files answer passage searches from their extracted text

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** OpenMetadata and Collate maintainers
- **Guard:** `ContextFilePassageSearchTest`, `DriveFileUploadIT`, `ContextFileIT`
- **Related:** ADR:2026-10-30-context-file-metadata-edits-preserve-content

## Context

Document memories summarize their sources. Agents need to find the original wording, including
text beyond the 200,000-character copy on the drive file.

## Decision

`GET /v1/contextCenter/drive/files/{id}/passages` and `/{id}/text` use the file GET's authorization
and visibility checks before reading the current content snapshot. Files without a snapshot use
their stored metadata text. Both responses use zero-based UTF-16 offsets into the same text.

Passage search uses case- and accent-insensitive BM25 over roughly 1,200-character windows with
roughly 200 characters of overlap. It returns up to five matches by default and ten at most,
preferring earlier offsets in a tie and dropping overlap with higher-ranked results. Text reads
default to 4,000 characters, allow up to 8,000 and clamp offsets beyond the end to EOF.

Search folds compatibility variants and removes combining marks other than kana voicing marks. Runs
of Han, kana (with the prolonged sound mark) and Hangul become overlapping code-point bigrams, so an
unspaced query matches words that are not adjacent; a single-character run stays one term.

## Consequences

Agents can quote passages and fetch surrounding text using the returned offsets. Search work is
local to one file and uses the existing 1,000,000-character extraction limit. A new extraction can
change the offsets.
