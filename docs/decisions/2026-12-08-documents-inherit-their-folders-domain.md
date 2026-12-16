# Documents and sub-folders inherit their folder's domain, and nothing else

- **Status:** Accepted
- **Revisions:** v1 2026-12-08 (initial); v2 2026-12-15 (sub-folders inherit their parent folder's domain);
  v3 2026-12-16 (the navbar domain filter lists what a folder passes down)
- **Deciders:** Karan Hotchandani
- **Guard:** `ContextFileIT` (`testAFileInheritsItsFoldersDomainButNotItsOwners`,
  `testAFilesOwnDomainWinsOverItsFolders`, `testAFoldersNewDomainReachesItsFiles`,
  `testMovingAFileSwitchesTheDomainItInherits`,
  `testADomainRuleLetsTheDomainSeeDocumentsInItsFolders`,
  `testASubFolderAndItsDocumentsTakeTheTopFoldersDomain`,
  `testASubFolderWithItsOwnDomainKeepsItForItsBranch`,
  `testAPickedDomainListsWhatItsFoldersPassDown`), `ContextFileRepositoryTest`
  (`aFileTakesOnlyItsFoldersDomain`, `aFilesOwnDomainWinsOverItsFolders`,
  `onlyADomainsReadLoadsTheFolder`, `aFoldersOwnersDoNotReachItsFilesSearchEntries`),
  `ListFilterTest.getDomainCondition_alsoMatchesWhatInheritsTheDomainFromAFolder`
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
- **The whole folder tree.** A folder with no domain of its own takes its parent folder's, the way a
  Drive directory takes its parent directory's, so a domain set on a top-level folder reaches every
  sub-folder and document below it. A sub-folder with its own domain starts a new branch: its
  sub-folders and documents take that one. A top-level folder has nothing above it, so it holds a
  domain only when one is set on it.
- **Owners are not inherited.** The person who uploads a document owns it. A folder's owners reach
  neither the document's reads nor its search entry (`FolderRepository` keeps the owners
  propagation off the `contextFile` child index).
- **Data products and tags are not inherited.** A data product is a deliberate grouping of assets, so
  a document joins one only when someone adds it.
- **Search.** `contextFile` is a child index of `folder` in `indexMapping.json`, so a folder's domain
  change is pushed to its documents' search entries by the same child propagation a schema uses for
  its tables (`ADD_DOMAINS_SCRIPT`, which overwrites only empty or inherited domains). That
  propagation reaches one level, so a folder's domain change is also sent on to the sub-folders that
  inherit it (`EntityRepository.getDomainInheritingDescendants`, walked a level at a time and
  stopping at a sub-folder with its own domain): their search entries are re-read from the database
  and their documents get the same push. Moving a document reindexes it with the new folder's domain.
  Folders cannot be moved, so a folder's place in the tree never changes what it inherits.

## Consequences

- A domain-scoped user (a `hasDomain()` rule) can read documents in a folder of their domain even if
  the documents carry no domain themselves, and loses them when the folder leaves the domain. The
  document's own sharing (Private, Shared) is checked separately and is unchanged: a Private document
  stays visible only to its owners and admins whatever its domain.
- The domain's Assets tab and the domain search filter show the inherited documents.
- With a domain picked in the navbar, the document and folder listings also return what inherits it
  from a folder, in their pages and totals. `ListFilter.getDomainCondition` finds it with one
  recursive query over the folder tree, which runs only for these two types and only under a pick.
  Other types match stored domain relationships only, as before.
- A read that asks for `domains` resolves the documents' folders in one batched relationship query
  and loads those folders in bulk, so a listing costs a fixed number of extra queries, not one per
  document. A read that does not ask for `domains` loads no folder.
- A domain change on a folder costs one batched query per level of inheriting sub-folders, a bulk
  re-read of those sub-folders, and one search update per chunk of their ids.
- With `contextFile` a child of `folder` in search, deleting or restoring a folder also deletes or
  restores its documents' search entries by `folder.id`, matching the database cascade, and a
  folder rename updates `folder.displayName` on its documents' entries.
