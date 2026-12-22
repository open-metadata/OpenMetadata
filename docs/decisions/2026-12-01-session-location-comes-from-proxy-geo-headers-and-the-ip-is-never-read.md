# A session's location comes from proxy geo headers; the client IP is never read

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** Rohit Jain, OpenMetadata UI team
- **Guard:** `SessionDeviceDetailsTest#neverRecordsTheClientIp`, `ActiveSessionsIT#listsSessionsWithDeviceAndLocationButNoIp`, `UserAgentDescriptionTest`
- **Related:** open-metadata/openmetadata-collate#7254

## Context
Active Sessions shows each signed-in device with an approximate location so a user can spot a
sign-in that is not theirs. A location can only be derived from the client IP, but storing IP
addresses makes every session row personal data, and behind a load balancer `getRemoteAddr()` is
the balancer's address unless forwarded headers are trusted, which is off by default.

## Decision
`SessionDeviceDetails` records only the `User-Agent` and a city, region and country read from geo
headers a CDN or proxy already sets (Cloudflare, CloudFront, App Engine, or the generic
`X-Geo-City` / `X-Geo-Region` / `X-Geo-Country`). It never calls `getRemoteAddr()` and never reads
`X-Forwarded-For`, `X-Real-IP` or any other IP header, so no IP reaches the session store, the API
or the UI. Without those headers the location is empty. The location is captured once, from the
request that creates the session: the login POST, the SAML ACS POST or the OIDC callback redirect,
all of which come from the user's browser. A session stores at most 512 characters of `User-Agent` and 100
characters per location part, enough for any real browser string or place name; longer values are
truncated, not rejected, so an oversized header never blocks a sign-in.

When sessions are listed, the server derives `browser`, `os` and `deviceType` from the stored
`User-Agent` (`UserAgentDescription`); clients display them and never parse the `User-Agent`
themselves. `browser` and `os` are display names, left out when not recognised. `deviceType` is
`Mobile` when the OS is iOS or Android, tablets included, and `Desktop` otherwise, including an
unrecognised client, because laptops and desktops send the same `User-Agent`. An iPad in iPadOS's
default desktop mode sends a Mac `User-Agent`, so it is indistinguishable from a Mac and shows as
macOS / `Desktop`.

## Consequences
No IP is stored, so the feature adds no new class of personal data and needs no GeoIP database or
external lookup. Deployments without a geo-adding proxy show "Unknown location". A session keeps
its sign-in location after the user moves.

The server cannot tell a header the proxy set from one the client sent, and it accepts the first
listed provider that has any header (Cloudflare first). A proxy only overwrites its own headers, so
even behind CloudFront or App Engine a client can send another provider's headers (for example
`CF-IPCountry`) and choose its own session's location; only a proxy that also strips every other
provider's headers makes it reliable. The location is therefore a hint for recognising a device,
not evidence of where a sign-in came from; the device list itself is what reveals an unknown
session. Revisit by trusting one configured provider's headers (default none)
if the location must be trustworthy, or if a deployment needs other header names.
