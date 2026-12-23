# The bulk client sends directories one tree level at a time, and a drive source does not look up a folder it sent in the same run

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** Akash Verma
- **Guard:** `ingestion/tests/unit/ingestion/sink/test_sink_directory_parents.py`,
  `ingestion/tests/unit/ingestion/source/drive/googledrive/test_googledrive.py`
  (`test_nested_folder_goes_out_while_its_parent_waits_in_the_bulk_buffer`)
- **Related:** #40101, open-metadata/openmetadata-collate#9438

## Context
The metadata sink buffers create requests and, at `bulk_sink_batch_size` (100) or at the end of the
run, sends them with one `PUT /<type>/bulk` call per entity type, parent types first (#24393). A
directory names a parent of its own type. The server's bulk endpoint resolves the parent of every
entity in a call before it stores any of them, so a directory whose parent is in the same call fails
with `Entity not found`. Drive sources yield folders depth first, so most nested folders share a call
with their parent: SFTP and SharePoint nested folders failed on the first run, and each later run
stored one more level. Google Drive looks a folder's parent up by name before it yields the folder;
the parent was still in the buffer, so Google Drive skipped the folder with a warning.

Sending directories one at a time, as the sink does for containers, also fixes this, at one HTTP
call per folder. Against a local server, 610 folders three levels deep took 5.6 to 7.4 s to create
and 7.8 to 8.9 s to update one at a time, and 1.9 to 6.6 s and 1.1 to 1.4 s split by tree level.

## Decision
- `OpenMetadata.bulk_create_or_update` splits a group of `CreateDirectoryRequest` by tree level, the
  number of parts in the parent's FQN, and sends one bulk call per level, shallowest first. Every
  other type still goes in one call per type.
- A drive source does not look a folder up by name when it sent that folder in the same run, since
  the folder may still wait in the buffer. Google Drive looks a parent up only when it did not send
  it this run. A source that needs the id of a folder it sent this run yields a `Barrier` first, so
  the buffer is stored before the lookup: Collate's SharePoint source does this before its first
  spreadsheet, whose parent is an id reference.

## Consequences
- A flush costs one bulk call per tree level it holds, not one call per folder.
- A folder whose parent failed to store fails in the next level's call; Google Drive no longer skips
  it with a warning.
- The level is the number of parts in the parent FQN, counted with `fqn.split_raw_name`, which never
  raises: a parent that is not a valid FQN fails only its own row at the server, as before the split.
- Revisit if the bulk endpoint learns to store the entities of one call in dependency order: the
  split could then go.
