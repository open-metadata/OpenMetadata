# Removing a chip in an open staged filter waits for Apply

- **Status:** Accepted
- **Revisions:** v1 2026-12-21 (initial)
- **Deciders:** Vamsi-klu
- **Guard:** the removable chips cases in `filter-select.test.tsx`, the chip case in
  `filter-select.focus.test.tsx`, the tag picker cases in `CreateMemoryModal.browser.test.tsx`
- **Related:** #41045, #33011, #33034, core `FilterSelect`

## Context
A `FilterSelect` with `triggerDisplay="chips"` shows its values as chips the user can remove. Its
types said two things: a staged filter commits on Apply, and removing a chip commits immediately.
In a staged filter the second rule broke the first, and every tick made before the removal was lost
in one of two ways. With focus in the menu, as after a tick, pressing the remove button moved focus
out and React Aria closed the menu before the click landed. Otherwise the removal called `onChange`
with the committed values, the parent passed them back, and the open filter took that as an outside
change and reset the staged set.

## Decision
- While a staged filter is open, its chips show the staged set. Removing one edits that set, Apply
  commits it, and Cancel, Escape or a press outside discards it. So does moving focus out of the
  menu from the keyboard, as before: there, a value is removed by unticking its row.
- While it is closed there is no Apply, so removing a chip commits at once. An immediate filter
  always does.
- Neither of the side effects of pressing a chip's remove button closes the filter. The press
  leaves focus in the menu, because React Aria closes the menu when focus leaves it. A scroll the
  field causes by losing a line is told apart from the user scrolling the field away, because React
  Aria closes the menu on either.
- A change to `selectedValues` from outside still resets the staged set of an open filter. Nothing
  tells the filter's own commits apart from outside ones, because an open staged filter makes none.

## Consequences
Every edit in an open staged filter follows one rule, the one `TreeSelect` already has. A form that
hosts one now drops a removal that was not applied, as it already drops a tick that was not applied;
before, a removal made without touching the menu was saved. The Context Center memory modal is the
one such form today. A form that wants its own Save to be the only commit uses the `immediate` mode
instead.
