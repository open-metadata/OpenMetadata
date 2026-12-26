# Downstream builds hide the email settings through a class-base hook that receives the limits config

- **Status:** Accepted
- **Revisions:** v1 2026-12-22 (initial)
- **Deciders:** UI team
- **Guard:** `SettingsRouter.test.tsx` ("SettingsRouter email routes"), `PlatformSettingsPanel.test.tsx` (email hidden once the limits config loads)
- **Related:** open-metadata/openmetadata-collate#2686, #41335, open-metadata/openmetadata-collate#9992

## Context
On Collate SaaS and Hybrid the SMTP settings are managed centrally, and an admin who edits them from the UI
breaks email delivery. The email routes and the settings-modal Email page live in OpenMetadata, so
Collate cannot remove them on its own. Collate decides from the limits config, which loads after the
routes first render.

## Decision
`GlobalSettingsClassBase.isEmailSettingsHidden(limitConfig)` returns `false` in OpenMetadata. When an
override returns `true`, `SettingsRouter` sends both email routes to Not Found and
`PlatformSettingsPanel` drops the Email page. Both call it as
`useLimitStore((state) => globalSettingsClassBase.isEmailSettingsHidden(state.config))`, so the
limits config is an argument rather than something an override reads through `getState()`, and the UI
re-evaluates when it loads. Collate returns `true` when `installationType` is `SAAS` (Free Tier
included) or `HYBRID`, where it manages SMTP; BYOC keeps the page.

## Consequences
The gate is UI-only: `PUT /api/v1/system/settings` still accepts `emailConfiguration` from an admin.
Server-side protection on SaaS relies on `EMAIL_CONFIG_SOURCE=ENV`, which makes the deployment own
the email settings and rejects writes through the API. An override that decides from anything other
than the limits config needs a new argument or subscription here, or it will not re-render.
