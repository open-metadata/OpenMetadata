# Context files answer passage searches from their extracted text

- **Status:** Accepted
- **Revisions:** v1 2026-12-03 (initial)
- **Deciders:** OpenMetadata and Collate maintainers
- **Guard:** `ContextFilePassageSearchTest`, `ContextFileTextServiceTest`, `DriveFileUploadIT`, `ContextFileIT`
- **Related:** ADR:2026-10-30-context-file-metadata-edits-preserve-content

## Context

Document memories summarize their sources. Agents need to find the original wording, including
text beyond the 200,000-character copy on the drive file.

## Decision

`GET /v1/contextCenter/drive/files/{id}/passages` and `/{id}/text` use the file GET's authorization
and visibility checks before reading the current content snapshot. Files without a snapshot use
their stored metadata text. Both responses use zero-based UTF-16 offsets into the same text.

Passage search uses BM25 over roughly 1,200-character windows with roughly 200 characters of
overlap. Fullwidth sentence endings work without trailing whitespace. Length normalization uses
at least the average window length. Search returns up to five matches by default and ten at most,
preferring earlier offsets in a tie. It clips lower-ranked windows to uncovered text and keeps
them only if a query term remains. Scores come from the original windows.

Search applies NFKD, removes marks following Latin, Greek, Cyrillic, Arabic, or Hebrew letters,
then applies NFC, locale-independent lowercase, and a small set of letter folds such as ł to l
and ß to ss. Runs of Han, kana (including the prolonged sound mark), Hangul, Thai, Lao, Khmer, and
Myanmar use overlapping bigrams of base characters with their following marks. A single-unit run
stays one term. Other words keep their marks. Numbers keep periods and commas between digits,
and single digits are terms.

Text reads default to 4,000 UTF-16 code units, allow up to 8,000, and clamp offsets beyond the end
to EOF. Either slice boundary moves back one code unit if it falls inside a surrogate pair.

## Consequences

Agents can quote passages and fetch surrounding text using the returned offsets. Search work is
local to one file and uses the existing 1,000,000-character extraction limit. A new extraction can
change the offsets.
