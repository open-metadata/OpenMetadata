# A page the UI opens in a new tab gets no opener

- **Status:** Accepted
- **Revisions:** v1 2026-12-23 (initial)
- **Deciders:** Harsh Vador
- **Guard:** `openmetadata-ui/src/main/resources/ui/eslint-rules/eslint-config.test.mjs`
- **Related:** #41571, #41573, #41540

## Context
A link or `window.open` call that opens a new tab hands the new page `window.opener` unless told
not to, and the new page can then navigate the UI's tab. Most links that open a new tab point at
URLs users or connectors supply. Fixes for single links kept coming back as new links without
`rel`, because nothing flagged a missing one while the code was written.

## Decision
- A JSX link that can open a new tab sets `rel="noopener noreferrer"`. This applies to `a`,
  `Link` (`to` or `href`) and `Button` (`href`), whether the URL or the `target` is a literal or
  computed. `react/jsx-no-target-blank` with `enforceDynamicLinks: 'always'` enforces it, and
  `settings.linkComponents` lists the components it checks.
- `window.open(url, '_blank', …)` passes a literal third argument that contains `noopener`; the
  codebase writes `'noopener,noreferrer'`. A missing, non-literal or `noopener`-less third argument
  fails the `no-restricted-syntax` entry in `eslint.config.mjs`.
- A caller does not use the return value of such a call: with `noopener`, `window.open` returns
  `null`.

## Consequences
New code that opens a tab fails lint until it drops the opener, so the gap cannot reopen silently.
A component that renders a link under another name, or under a dotted name such as
`Typography.Link`, is not checked until it is added to `linkComponents` (the rule cannot match
dotted names). Spread props are not checked, because flagging them reports pass-through test mocks
rather than real links. A feature that needs to talk to the tab it opened, such as a sign-in popup,
cannot use `window.open(…, '_blank')`. It needs a named window or `postMessage` from the child, and
that is a change to this record.
