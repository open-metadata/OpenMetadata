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
 * User-level steps on an asset's Contract tab: opening the editor, filling its
 * tabs, building semantic rules in the query builder and saving. Each step
 * confirms its own effect in the DOM.
 */
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { pickOption } from '../advanced-search/queryBuilder';
import '../entity-matrix/entityMatrix';

export const editor = () => page.getByTestId('add-contract-card');
export const editorTab = (name: string) =>
  editor().getByRole('tab', { name, exact: true });
export const semanticCard = (index: number) =>
  page.getByTestId(`contract-semantics-card-${index}`);
/** Rule `index` of the semantic being edited (a saved one shows its rules read-only). */
export const rule = (index: number) =>
  page
    .getByCSS('.expanded-active-card')
    .getByTestId(`query-builder-rule-${index}`);
export const saveButton = () => page.getByTestId('save-contract-btn');

/** Opens the Contract tab of the mounted asset page. */
export const openContractTab = async () => {
  await userEvent.click(page.getByTestId('contract'));
};

/** From the empty Contract tab, opens the editor for a new contract. */
export const startNewContract = async () => {
  await expect.element(page.getByTestId('no-data-placeholder')).toBeVisible();
  await userEvent.click(page.getByTestId('add-contract-button'));
  await expect.element(page.getByTestId('add-contract-menu')).toBeVisible();
  await userEvent.click(page.getByTestId('create-contract-button'));

  await expect.element(editor()).toBeVisible();
};

export const fillContractName = async (name: string) => {
  const input = page.getByTestId('contract-name').getByRole('textbox');
  await userEvent.fill(input, name);

  await expect.element(input).toHaveValue(name);
};

/** Opens the contract actions menu (edit, run, export, import, delete). */
export const openActions = async () => {
  await userEvent.click(page.getByTestId('manage-contract-actions'));

  await expect
    .element(page.getByTestId('contract-action-dropdown'))
    .toBeVisible();
};

export const pickAction = async (testId: string) => {
  await openActions();
  await userEvent.click(page.getByTestId(testId));
};

/** Somewhere neutral to click so an open popup commits and closes. */
const semanticsHeading = () =>
  editor().getByText('Business semantics and documentation requirements');

/**
 * Types `label` in the value box and picks the suggestion it fetched. The
 * list is searched after a debounce, so the click waits until every option
 * shown matches what was typed: a click on the unfiltered list could land on
 * an option the filtered one is about to replace.
 */
export const pickSuggestion = async (scope: Locator, label: string) => {
  const input = scope.getByRole('combobox');
  await userEvent.fill(input, label);
  // Only this box's own list: another popup may still be closing.
  const options = () => {
    const list = input.element().getAttribute('aria-controls');

    return list
      ? Array.from(document.querySelectorAll(`[id="${list}"] [role="option"]`))
      : [];
  };

  await expect
    .poll(() => {
      const shown = options();

      return (
        shown.length > 0 &&
        shown.every((option) => option.textContent?.includes(label))
      );
    })
    .toBe(true);

  await userEvent.click(page.getByRole('option', { name: label, exact: true }));
};

/** A rule's value, as the widget for its field and operator takes it. */
export interface RuleValue {
  /** Picked from the suggestions the value box fetches. */
  pick?: string;
  /** Typed in a text box. */
  text?: string;
  /** Typed in a number box. */
  number?: string;
  /** A date (`yyyy-MM-dd`). */
  date?: string;
  /** A date range: its first and last day. */
  range?: [string, string];
}

/** Fills a typed value and confirms the box holds it. */
const fillValue = async (input: Locator, value: string) => {
  await userEvent.fill(input, value);

  // Compared as text: a number box reports its value as a number.
  await expect
    .poll(() => (input.element() as HTMLInputElement).value)
    .toBe(value);
};

/** Sets the value of rule `index` of the semantic being edited. */
export const setRuleValue = async (
  index: number,
  { pick, text, number, date, range }: RuleValue
) => {
  const value = rule(index).getByTestId('advanced-search-value');
  if (pick !== undefined) {
    await pickSuggestion(value, pick);
  }
  if (text !== undefined) {
    await fillValue(value.getByTestId('advanced-search-value-text'), text);
  }
  if (number !== undefined) {
    await fillValue(value.getByTestId('qb-number-input'), number);
  }
  if (date !== undefined) {
    await fillValue(value.getByCSS('input[type="date"]'), date);
  }
  if (range) {
    await fillValue(value.getByTestId('query-date-value-0'), range[0]);
    await fillValue(value.getByTestId('query-date-value-1'), range[1]);
  }
  // Leave no popup open over the next control.
  await userEvent.click(semanticsHeading());
};

/**
 * Fills rule `index` of the semantic being edited: its field, its operator
 * and (unless the operator takes none) its value.
 */
export const fillSemanticRule = async (
  index: number,
  { field, operator, ...value }: RuleValue & { field: string; operator: string }
) => {
  const row = rule(index);
  // Picked from the full list, as the operator is, not typed as a filter: a
  // new rule's field box already shows its first field (Owners), and typing
  // into it switches the box into filtering, whose re-render can close the
  // popup the click opened before the pick lands. The semantics editor lists
  // a dozen fields, all rendered.
  await pickOption(row.getByTestId('advanced-search-field-select'), field, {
    filter: false,
    leave: semanticsHeading,
  });
  await pickOption(
    row.getByTestId('advanced-search-operator-select'),
    operator,
    { filter: false, leave: semanticsHeading }
  );
  await setRuleValue(index, value);
};

/** Fills the name and description of semantic `index`, which is being edited. */
export const nameSemantic = async (
  index: number,
  name: string,
  description: string
) => {
  await userEvent.fill(page.getByCSS(`#semantics_${index}_name`), name);
  await userEvent.fill(
    page.getByCSS(`#semantics_${index}_description`),
    description
  );
};

/** Saves the semantic being edited and confirms its card shows `name`. */
export const saveSemantic = async (index: number, name: string) => {
  await userEvent.click(page.getByTestId('save-semantic-button'));

  await expect
    .element(semanticCard(index).getByText(name, { exact: true }))
    .toBeVisible();
};

/**
 * Types `text` into the rich-text editor of the tab shown (the description on
 * Contract Details, the body on Terms of Service), replacing what it held.
 */
export const typeInEditor = async (text: string) => {
  const box = editor()
    .getByRole('tabpanel')
    .getByCSS('.om-block-editor[contenteditable="true"]');
  await userEvent.fill(box, text);

  await expect.element(box).toHaveTextContent(text);
};

/** Adds `name` to the contract's owners. */
export const pickOwner = async (name: string) => {
  const field = page.getByTestId('contract-owners');
  const input = field.getByRole('combobox');
  // The picker fetches users and teams only once focused, and the box opens
  // on typing only if it has options at that moment: typed before the first
  // list is in, the text stays in a closed box. So focus it and wait for that
  // list first.
  await userEvent.click(input);

  await expect
    .poll(() => {
      const list = input.element().getAttribute('aria-controls');

      return list
        ? document.querySelectorAll(`[id="${list}"] [role="option"]`).length
        : 0;
    })
    .toBeGreaterThan(0);

  await pickSuggestion(field, name);
  await userEvent.keyboard('{Escape}');

  await expect.element(field.getByText(name)).toBeVisible();
};

/**
 * Imports `yaml` through the import modal `button` opens: from the empty
 * tab's add menu, or the actions menu once a contract exists.
 */
export const importYaml = async (button: string, yaml: string) => {
  if (page.getByTestId('manage-contract-actions').query()) {
    await openActions();
  } else {
    await userEvent.click(page.getByTestId('add-contract-button'));
  }
  await userEvent.click(page.getByTestId(button));
  await userEvent.upload(
    page.getByTestId('file-upload-input'),
    new File([yaml], 'contract.yaml', { type: 'application/yaml' })
  );
  const importButton = page.getByTestId('import-button');

  await expect.element(importButton).toBeEnabled();

  await userEvent.click(importButton);
};

/** The schema table's header checkbox, which selects every row of the page. */
export const selectAll = () =>
  page.getByRole('checkbox', { name: 'Select all' });

/**
 * Toggles the page's rows through the header checkbox's label (its input is
 * visually hidden) and confirms the checkbox now reads `checked`.
 */
export const setPageSelected = async (checked: boolean) => {
  await userEvent.click(
    page.getByCSS('[role="columnheader"] label[slot="selection"]')
  );

  await expect
    .poll(() => (selectAll().element() as HTMLInputElement).checked)
    .toBe(checked);
};

/**
 * Records the file name of every download the page starts (it clicks an
 * `<a download>` it builds), and keeps the browser from saving it.
 */
export const recordDownloads = () => {
  const files: string[] = [];
  const onClick = (event: MouseEvent) => {
    const anchor = event.target as HTMLAnchorElement;
    if (anchor instanceof HTMLAnchorElement && anchor.download) {
      files.push(anchor.download);
      event.preventDefault();
    }
  };
  document.addEventListener('click', onClick, true);

  return {
    files,
    stop: () => document.removeEventListener('click', onClick, true),
  };
};
