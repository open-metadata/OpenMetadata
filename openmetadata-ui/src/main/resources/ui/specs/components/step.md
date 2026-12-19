# Step

## Metadata

| | |
| --- | --- |
| **Name** | Step |
| **Category** | Navigation / progress |
| **Status** | Legacy |
| **Styles** | [`src/styles/components/step.less`](../../src/styles/components/step.less) |
| **Component** | `ProgressSteps` from `@openmetadata/ui-core-components` (the Ant Design `Steps` it replaced is removed). `step.less` keeps the legacy `.ingestion-*` deploy indicator classes. |

## Overview

**Use when** guiding the user through an ordered, multi-stage flow — service
creation, ingestion setup, task-resolution incident stages.

**Don't use when** the sections are non-sequential (use [Tabs](tabs.md)) or
the flow is a single screen — a stepper adds noise without a real sequence.

## Anatomy

```
  ●───────────●───────────○───────────○
  │           │           │           │
Connect    Configure   Schedule     Review   ← titles
completed   active      pending     pending
```

Parts: **step node** (`ingestion-rounder` / `ant-steps-item-icon`),
**connector tail** (`ant-steps-item-tail`), **title**, and a completed
checkmark (`::after` content `\2713`).

## Tokens used

| Part | Token |
| --- | --- |
| Node top offset / margin | `--om-space-2_4` |
| Node stacking | `--om-z-1` |
| Checkmark offset | `--om-space-4` |
| Checkmark size | `--om-font-size-xs` |
| Checkmark weight | `--om-font-weight-black` |
| Title size (small) | `--om-font-size-xs` |
| Incident-tail color | `--om-legacy-color-757575` |
| Active / completed accent (semantic) | `--om-color-fg-brand` |

> Legacy `@`-vars (`@primary-color`, `@primary-1`, and per-status `@purple/@blue/@yellow/@green`) carry color in the `.less`; new work should reference semantic tokens.

## Props / API

Use `ProgressSteps` from `@openmetadata/ui-core-components` (for example
`IngestionStepper`); see the component's own props for its API. The Ant Design `Steps`
API is gone with the package. The token and state tables below describe the legacy
`.less` styles that remain.

## States

| State | Treatment |
| --- | --- |
| Active (`process`) | node border `--om-color-fg-brand`; title `--om-color-text-primary` |
| Completed (`finish`) | filled node + checkmark; title `--om-color-fg-brand` |
| Pending (`wait`) | muted node/tail; default title color |
| Error / incident status | per-status icon tint (`new`, `ack`, `assigned`, `resolved`) |

## Code example

```less
.custom-step {
  .ingestion-rounder {
    margin-top: var(--om-space-2_4);
    z-index: var(--om-z-1);
  }
  .ingestion-rounder.active {
    border-color: var(--om-color-fg-brand);
  }
  .ingestion-rounder.completed::after {
    content: '\2713';
    font-size: var(--om-font-size-xs);
    font-weight: var(--om-font-weight-black);
    margin-top: calc(-1 * var(--om-space-4));
    color: var(--om-color-fg-brand);
  }
}
```

## Cross-references

- [Tabs](tabs.md) · [Form](form.md) · [Button](button.md)
- Foundations: [Color](../foundations/color.md), [Spacing](../foundations/spacing.md), [Typography](../foundations/typography.md)
