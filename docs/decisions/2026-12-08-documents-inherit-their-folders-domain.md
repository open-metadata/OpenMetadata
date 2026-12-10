# Documents inherit their folder's domain, and nothing else

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial)
- **Deciders:** Karan Hotchandani
- **Guard:** `ContextFileIT` (`testAFileInheritsItsFoldersDomainButNotItsOwners`,
  `testAFilesOwnDomainWinsOverItsFolders`, `testAFoldersNewDomainReachesItsFiles`,
  `testMovingAFileSwitchesTheDomainItInherits`,
  `testADomainRuleLetsTheDomainSeeDocumentsInItsFolders`), `ContextFileRepositoryTest`
  (`aFileTakesOnlyItsFoldersDomain`, `aFilesOwnDomainWinsOverItsFolders`,
  `onlyADomainsReadLoadsTheFolder`, `aFoldersOwnersDoNotReachItsFilesSearchEntries`)
- **Related:** ADR:2026-12-07-documents-link-data-assets-through-related-entities

## Context

Context Center documents (`contextFile`) carry domains, and domain policies (`hasDomain()`) apply
to them. Uploading many files into a folder that belongs to a domain otherwise means setting the
domain on each file by hand. Data assets already solve this by inheriting a parent's domain (a
table takes its schema's), so a document should take its folder's.

## Decision

- **Domains only.** A document with no domain of its own takes its folder's domains, marked
  `inherited: true`, on every read (GET, listings, the policy check's resource context) and in its
  search entry. The parent is the folder the document is in (`folder --CONTAINS--> contextFile`).
- **Explicit wins.** A domain set on the document replaces the inherited one; it is never merged.
  Removing it makes the document inherit again. Inherited domains are never written as relationships.
- **No chain beyond the folder.** A document takes exactly what its folder holds. A folder does not
  inherit from its parent folder today, so a document in an undomained sub-folder inherits nothing.
  Making folders inherit would extend this to the whole tree with no change here.
- **Owners are not inherited.** The person who uploads a document owns it. A folder's owners reach
  neither the document's reads nor its search entry (`FolderRepository` keeps the owners
  propagation off the `contextFile` child index).
- **Data products and tags are not inherited.** A data product is a deliberate grouping of assets, so
  a document joins one only when someone adds it.
- **Search.** `contextFile` is a child index of `folder` in `indexMapping.json`, so a folder's domain
  change is pushed to its documents' search entries by the same child propagation a schema uses for
  its tables (`ADD_DOMAINS_SCRIPT`, which overwrites only empty or inherited domains). Moving a
  document reindexes it with the new folder's domain.

## Consequences

- A domain-scoped user (a `hasDomain()` rule) can read documents in a folder of their domain even if
  the documents carry no domain themselves, and loses them when the folder leaves the domain. The
  document's own sharing (Private, Shared) is checked separately and is unchanged: a Private document
  stays visible only to its owners and admins whatever its domain.
- The domain's Assets tab and the domain search filter show the inherited documents. The REST
  listing's `domainId` filter matches stored domain relationships only, as it does for tables, so it
  does not return documents that only inherit the domain.
- A read that asks for `domains` resolves the documents' folders in one batched relationship query
  and loads those folders in bulk, so a listing costs a fixed number of extra queries, not one per
  document. A read that does not ask for `domains` loads no folder.
- With `contextFile` a child of `folder` in search, deleting or restoring a folder also deletes or
  restores its documents' search entries by `folder.id`, matching the database cascade, and a
  folder rename updates `folder.displayName` on its documents' entries.
