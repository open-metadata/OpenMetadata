# UI bootstrap reads cache config across reloads and settings per page load

- **Status:** Accepted
- **Revisions:** v1 2026-12-18 (initial)
- **Deciders:** OpenMetadata UI maintainers
- **Guard:** `BootstrapRequestCache.test.ts`, `bootstrapRequestCacheAPI.test.ts`, `AuthProvider.test.tsx` ("cached settings and profiles from the previous user"), `playwright/e2e/Flow/BootstrapRequestCache.spec.ts`
- **Related:** `src/utils/BootstrapRequestCache.ts`, `src/rest/bootstrapCacheInterceptor.ts`

## Context
Every page load repeated the same config, settings, version and profile reads. Caching them
saves the requests, but only writes made through this tab's `axiosClient` can invalidate a cached
read. A change made by another tab, another admin, an API client or the server stays invisible to
a cached read. Settings editors load a setting and PUT the whole value back, so an editor that
starts from a stale copy reverts someone else's change.

## Decision
1. **Config that changes only at deploy or admin setup** is cached in memory and sessionStorage:
   `/system/config/auth`, `/system/config/authorizer`, `/system/config/rdf`, and profile-only
   `/users/name/{name}?fields=profile`. An entry is fresh for 5 minutes, then served stale for up to
   60 minutes while it refreshes. A page reload does not refetch it.
2. **Settings read at app load** (`getBootstrapSettingsByType`) are shared within one page load
   (one request for concurrent callers, 5 minutes in memory) and are never persisted or served
   stale, so a reload always reflects the server.
3. **Settings editors, the theme, the login config and `/system/version` are never cached.** Editors
   use `getSettingsByType`, which always reads the server. The theme editors start from the theme
   loaded at app start (`/system/config/customUiThemePreference`) and save it back whole. NavBar compares the version with the loaded
   one to detect an upgrade.
4. **Invalidation:** any non-GET request through `axiosClient` to `/system/*` drops cached `system:`
   reads, and one to `/users*` drops cached `users:` reads, whether the write succeeds or fails.
   Sign-out and session expiry clear the whole cache.
5. **Limits:** 150 entries in memory (least recently used evicted first) and in sessionStorage
   (expired items first, then the least recently loaded or published; a cache hit does not rewrite
   storage). At most 150 requests in flight are tracked; a read beyond that goes straight to the
   server and is neither shared nor cached. A request times out after 30 seconds, which rejects its
   callers and releases the key. A response that arrives after its key was invalidated or refetched
   is delivered to its callers but never cached.

## Consequences
A config change made outside the tab can take up to 65 minutes to appear, even after a reload.
An admin who changes auth or RDF config elsewhere should expect other open tabs to lag.
A setting or theme change made elsewhere appears on the next page load. A new cached reader must say which
class above it belongs to. A reader whose value is edited and written back whole belongs in class 3.
Revisit if the server starts sending change notifications or ETags for these endpoints.
