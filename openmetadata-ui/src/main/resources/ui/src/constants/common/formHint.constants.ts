/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/**
 * Width of the Form Hint column, per the approved design. HookForm's
 * `fieldDocDisplay="panel"` renders the column at this width.
 */
export const FORM_HINT_COLUMN_WIDTH = 380;

/**
 * Width of the form column beside the Form Hint. The approved design pairs a
 * 1024px modal with a 642px form, but the real Data Quality form needs the
 * ~772px it had before the hint moved inside the modal — at 642px its
 * test-level cards wrap. Widths are derived from this so the form column stays
 * the same whether the hint is shown or hidden; only the hint appears or
 * disappears.
 */
export const FORM_COLUMN_WIDTH = 772;

/** Width of a form modal while its Form Hint column is shown. */
export const FORM_WIDTH_WITH_HINT = FORM_COLUMN_WIDTH + FORM_HINT_COLUMN_WIDTH;

/**
 * Widths of a form drawer with its Form Hint column shown or hidden. Drawers
 * size by viewport rather than by the form column, so every form drawer opens
 * at the same width.
 */
export const FORM_DRAWER_WIDTH_WITH_HINT = '80vw';
export const FORM_DRAWER_WIDTH_WITHOUT_HINT = '60vw';

/**
 * Gap between a focused field and its floating hint in a 560px drawer: the
 * body's 24px padding plus the drawer's 12px inset, so the card clears the
 * drawer instead of covering the field.
 */
export const FORM_HINT_POPOVER_OFFSET = 36;
