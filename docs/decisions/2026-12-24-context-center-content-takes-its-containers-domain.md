# Context Center content is written into its container's domain

- **Status:** Accepted
- **Revisions:** v1 2026-12-24 (initial) · v2 2026-12-25 (data product moves; names that cannot be checked) · v3 2026-12-25 (generated folder names) · v4 2026-12-25 (what is about moved contents) · v5 2026-12-25 (versions and changes name no hidden container)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `KnowledgePageDomainIT`, `ContextFileDomainIT`, `ContainerSearchNamesTest`
- **Related:** ADR:2026-10-21-domain-moves-are-authorized-in-the-write-pipeline,
  ADR:2026-11-03-a-create-is-authorized-against-its-stored-container,
  ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view,
  ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface

## Context
Articles, document folders, files and memories sit in containers, but none of them took the
container's domain. A file uploaded to a Finance folder had no domain, and content without a domain
is open to everyone. The Context Center menu and the Articles list are read from the search index,
which applies policies only while an admin has switched enforcement on for search, so by default they
name articles of domains the reader is not in.

## Decision
- **Written, not inherited.** An article, sub-article, folder or file is given its container's
  domains when it is created or moved, over any the request names. A container without a domain
  changes nothing. Reads do not inherit: content without a domain stays visible to everyone, also
  inside a container that has one, and an upgrade changes no existing content.
- **Contents follow.** When a container's domain changes, everything below it that held exactly the
  old domain moves too, with the memories of those articles and files, archived content included. An
  item with no domain or another one stays, and so does what is below it. Clearing a container's
  domain moves nothing, because it would open the whole subtree. The same holds when a data product
  takes a container to its new domain.
- **Moves are authorized.** Creating in, or moving to, a container needs access to its domain.
- **Enforcement follows the platform's toggles.** The menu and the filtered lists are search reads,
  so they apply policies while the search toggle is on, as every other search read does. There is no
  exception for Context Center; the settings page warns while the toggle is off.
- **The menu and lists do not show domains.** They list what the reader may open; an item's domain is
  in its details.
- **A container the reader may not view is not named** as the `parent` or `folder` of an item they may.
  Search hits and the agents' search carry a copy of that name, which `ContainerSearchNames` removes.
  Where a request leaves out what is needed to check it, the name goes too, and nobody from whom one could
  be hidden can group search results by it.
- **The menu does not show such an item.** Its levels follow the containers, and finding the items below
  hidden ones would check every article on each load. The Articles list and search show it.

## Consequences
Giving a domain to a folder that had none does not restrict what is already inside it. A fully
qualified name still contains the names of its containers, as it does for tables. A new kind of
Context Center content must be added to `ContainerDomains`. Revisit if content without a domain
should ever be hidden by default.

## Amendment (v3, 2026-12-25)
**An article folder gets a generated `name`**, as articles do, and what a person types is its
`displayName`. The name is part of the fully qualified name of everything inside, so a typed one would
put `?`, `#` and `/` into the address of each article, and tell a reader who may not view the folder what
it is called. Folders made through the API keep the name they are given.

## Amendment (v4, 2026-12-25)
**Tasks, announcements and conversations about moved contents follow them** to the new domain. Contents
move without an update event of their own, which is what `DomainSyncHandler` acts on for every other
domain change, so `ContainerDomains` asks for the same sync once the move is committed. It runs in the
background, because a folder can hold thousands of articles.

## Amendment (v5, 2026-12-25)
A page, folder or file also does not name a container its reader may not open in the change that says
where it was moved from and to. Neither do the stored versions of a page.
