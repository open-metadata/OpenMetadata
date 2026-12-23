# A listing filters its rows in SQL compiled from the caller's policies, and checks rows one at a time only where SQL cannot decide them

- **Status:** Accepted
- **Revisions:** v1 2026-11-13 (initial); v2 2026-12-02 (team subtree limit); v3 2026-12-10
  (`get_test_definitions` reads through the caller's scope); v4 2026-12-18 (bounded incident listings);
  v5 2026-12-21 (cursors of a listing checked row by row)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `RowFilterDifferentialIT`, `ListRowPolicyConditionsIT`, `ListRowAuthorizationIT`,
  `RowFilterCompilerTest`, `SqlRowFilterRendererTest`, `ListFilterAccessScopeTest`,
  `ListingConditionGuardTest`, `ListCountCacheTest`, `McpOwnershipRuleToolsIT`,
  `ListCursorReadableRowsIT`, `ListCursorsTest`, `FilteredListScanTest`
- **Related:** `docs/plans/2026-11-09-list-access-scope-design.md`;
  supersedes ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read;
  ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads

## Context
ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read checks a listing's rows in the JVM,
page by page, whenever `RowDecisionGate` finds a rule that could refuse one. `paging.total` counts
every row. An offset listing drops rows without refilling, and a cursor page that spends its refill
budget comes back short. A listing is authorized against its type before any row is read, so a
conditional allow such as `ViewAll` with `isOwner()` answers 403 to the whole listing.

## Decision
- A type-level listing in `EntityResource`, by cursor or by offset, and its count ask the authorizer
  for a `CallerScope`. `DefaultAuthorizer.listScope` calls `ListAccess.forCaller`. It compiles the
  caller's policies (`SubjectCache.getPolicies`) and the deny rules of the teams that own rows
  (`TeamPolicySnapshot`) into a `RowFilter`, which is `AllRows`, `NoRows` or `Where(predicate)`.
  `RowFilterCompiler` combines rules as `PolicyEvaluator.hasPermission` does. `authorize` stays the
  source of truth. The SQL selects exactly the rows it allows or, where it cannot, a superset of
  them.
- `RowStorages` declares 26 types. For each, it names the table that stores the type and where its
  owners, domains and reviewers come from: the row's own relationships, an inherited parent, or
  none. For a type it does not declare, owner, domain and reviewer conditions become an `Approx`
  with a lower and an upper bound. So do tag conditions, the functions `ConditionTranslator` does
  not translate, and a team subtree larger than 2,000 teams or the Organization.
- An exact plan replaces the per-row check. The page fills to its limit, and `paging.total` counts
  only the rows the caller may read. An inexact plan renders the bound that selects a superset, and
  each row is checked after the query, with the refill budget and sealed cursors of the earlier
  record.
- A type-level listing whose compiled scope allows some row for each of the entry check's operations
  skips the entry check, because a check on the type alone cannot see the rows a condition allows.
  A `NoRows` plan and a listing through a parent, such as a service, keep the entry check and its
  error.
- A listing whose rows another entity authorizes keeps the per-row check. A test case is decided by
  ViewTests on the entity it tests. The earlier record's rules for `AuthRequest` listings and
  `/history` still hold.
- A count scoped to a caller is never read from or written to `ListCountCache`, because its key
  leaves the caller out.
- Every `ListFilter` subclass that overrides `getCondition` appends the scope. A DAO query of a
  declared type qualifies the condition with the name it reads the listed table under: the table's
  name, or the alias it passes, as `UserDAO` does. `ListingConditionGuardTest` checks the queries
  that name the table through `<table>`.
- The condition reaches the query as text, an exception to
  ADR:2026-11-03-dao-statements-bind-every-value. It inlines ids as typed UUIDs, and FQN hashes and
  `LIKE` patterns only after each hash matches `[0-9a-f]{32}(\.[0-9a-f]{32})*`, so no name reaches
  the SQL.
- A soft-deleted user or team reaches no row, as on the read path. Team membership counts only live
  users, and a deleted team brings no deny rules. An item read of a stored procedure or an API
  endpoint loads its parent with only the parent's live owners, as a table's read and every listing
  do.
- `TeamPolicySnapshot` keeps the snapshots of the last 4 policy generations, each for
  `SubjectCache.POLICIES_TTL` (2 minutes). A team or policy change made on another server is then
  seen within the bound the compiled policies already have. A snapshot keeps at most 256 team
  subtrees. The 2,000-team limit bounds the list of team ids the SQL renders.

## Consequences
- When its plan is exact, a listing under conditional rules costs one page query and one count
  query, with no authorization per row. It returns full pages and exact totals.
- For an exact plan, the SQL is the authorization. A wrong `RowStorages` entry or translation
  returns wrong rows with no check behind it. `RowFilterDifferentialIT` lists every declared type
  under owner, domain, team and no-owner deny rules, and with the seeded owner rule as the only
  view grant, and compares each listing with the item reads, on MySQL and PostgreSQL. A type added
  to `RowStorages` needs fixtures there.
- A scoped count runs its correlated conditions on every page, uncached. Each team that holds a deny
  policy adds an owner subquery. Their cost was not measured.
- An `Authorizer` that does not override `listScope` checks every row of every page.
- Search-backed lists, `/history`, time-series lists, custom list endpoints, MCP tools and filters
  built outside `EntityResource` keep their current checks. A list filter can still be built
  without a scope. The later steps of `docs/plans/2026-11-09-list-access-scope-design.md` cover
  them.
- Revisit the 2,000-team limit, the 4 generations and the 256 subtrees if a tenant's team graph or
  policy churn outgrows them.

## Amendment

v3 2026-12-10: the MCP tool `get_test_definitions` authorizes ViewBasic at entry, then compiles
and applies the caller's list scope. When the scope does
not decide every row, each row is checked and the page, its `hasMore` and its cursor depend only on
the rows the caller may read
(ADR:2026-12-10-ai-context-search-admits-callers-whose-view-is-conditioned-on-the-item). The
other MCP tools keep their current checks.

v4 2026-12-18: When the flat incident listing must check individual rows, it reads at most
1,000 candidates per request. Its continuation resumes where the scan stopped, including after
a short or empty page. The total counts the readable rows seen so far and is a lower bound while
more candidates remain. The Incident Manager uses the continuation for forward navigation through
individual incidents. This keeps permission checks bounded and lets the caller reach readable
incidents beyond the first batch.

A numbered page that exceeds the scan window keeps its requested readable offset in the
continuation. Permission decisions are cached for at most 1,000 test cases within a request.
Permission-scoped test result searches apply the same check within the 10,000-hit search window.

v5 2026-12-21: a listing checked row by row builds both cursors from the rows it returns: `after`
from the last, `before` from the first. A page with no readable row keeps reading, 200 rows at a
time, up to 10,000 rows (`FilteredListScan`); past that it returns empty with no onward cursor, and
the rows beyond are not reachable by paging for that caller. A page that has rows keeps the budget of
5 reads and 1,000 rows, counted from the read that finds the first readable row. While a Fernet key is set, such a listing takes back only cursors the server
sealed and answers any other cursor with 400; exact and registry listings keep plain cursors and
accept them. An empty page offers back the cursor it was given. A caller whose scope changes between
two requests, through a policy change or a different `fields`, can get 400 on a cursor from before
and starts again from the first page.

The context-file listing, with and without `orderBy`, follows this rule: every caller but an admin
has each file checked against its sharing as well as the caller's policies, a page is refilled past
the files left out, and its cursors are built from the files returned and sealed. The sharing check
belongs to these two listings; a file's version history is decided as before. The listing accepts a
limit from 0 to 1,000,000 and answers any other with 400.
