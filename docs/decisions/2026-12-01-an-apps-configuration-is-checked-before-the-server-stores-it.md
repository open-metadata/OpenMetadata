# An app's configuration is checked before the server stores it, by a method separate from the check before a run

- **Status:** Accepted
- **Revisions:** v1 2026-12-01 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `AppConfigurationCheckTest` (each shipped app refuses a configuration it cannot read, with its message, and accepts a good one; the default accepts every configuration; an app that inherits the default is not built), `AppConfigurationSaveCheckIT` (a refused configuration on POST, PUT, PATCH by id and PATCH by name, or a `move` out of the configuration, answers 400 and leaves the stored app and its schedule as they were; a caller without edit rights gets 403 before the check; an accepted configuration is stored and rescheduled)
- **Related:** none

## Context

An app's settings are its `appConfiguration`. The PATCH paths of `AppResource` stored the patched
app first, then deleted the scheduled job, and only then asked the app to install itself, so an app
that refused the new configuration answered 400 after the refused configuration was stored. A later
GET returned it, and every later reinstall (`/schedule`, `/restore`, `/deploy`) read it. The PUT path
deleted the scheduled job before it installed, so a refused PUT stored nothing but left the app
unscheduled. `SearchIndexApp`, `CacheWarmupApp`, `RdfIndexApp` and `DataInsightsReportApp` checked
their configuration with a message only in `validateConfig`, before a trigger. Three of them also
parse it in `init` at install, which a PATCH reached only after the store. So a configuration they
could not read was stored, and failed at the reinstall or at the next run.

## Decision

- `AbstractNativeApplication#validateConfigForSave(Map<String, Object>)` checks the configuration
  an app is about to store. It reads only the configuration and has no side effect. By default it
  accepts every configuration.
- It is a separate method from `validateConfig`. An app may use `validateConfig` to refuse a run
  because of the server's state rather than the configuration's content, and such an app must still be
  able to save its settings. The four shipped apps move their parse into the new method, and their
  `validateConfig` calls it, so the check before a trigger and its messages are unchanged.
- `AppResource` runs the check on POST, PUT, and both PATCH paths, after authorization and before
  the store and before any scheduler change. For a PATCH the patch is applied to the stored app in
  memory to get the configuration that would be stored, and a patch that does not touch
  `appConfiguration` is not checked. A refused check answers 400 with the app's message.
- `ApplicationHandler#validateConfigurationForSave` reaches the method on an instance built by the
  app's constructor alone. It does not call `init`, which registers the app in the application
  context and, for some apps, parses the configuration, and it does not install, schedule or store
  anything, and it changes no bot or role. The handler builds an instance only for an app whose
  class declares its own check, meaning the `validateConfigForSave` the class resolves is not the one
  `AbstractNativeApplication` declares. An app that inherits the default is not built, because the
  default accepts every configuration. A class that is not a native application, or that cannot be
  found, has nothing to check.

## Consequences

- An app that shipped with a configuration its check now refuses is not changed by this record. The
  check applies to the next write.
- A new app that validates its settings overrides `validateConfigForSave`, and its constructor must
  not write anything, because the server builds an instance for each write of its configuration.
  `DataInsightsReportApp`'s constructor builds a repository that registers itself in `Entity`; the
  save path already did that through `AppRepository.prepare`.
- Revisit if an app needs the stored app, not only the configuration, to decide.
