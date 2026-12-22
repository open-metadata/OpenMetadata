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
 * A classification's tags table: each tag's enable/disable switch, which a
 * role without EditAll, or a disabled classification, cannot use, and which
 * leaves the table on the page it was used on; and the Add
 * Tag form, whose domain lands in the create request. That the server keeps
 * the domain and the disabled flag is TagResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import { DOMAINS } from '../fixtures/domains';
import { many } from '../fixtures/entities';
import { encodeCursor } from '../fixtures/paging';
import { ADMIN, DATA_CONSUMER, Persona } from '../fixtures/personas';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { classificationOf, serveClassificationPage, tagOf } from './tagPage';

const CLASSIFICATION = classificationOf('PwToggles', 3);
const TAG = tagOf(CLASSIFICATION, 'PwToggleTag', 3);

const openClassification = async (persona: Persona) => {
  await renderApp(`/tags/${CLASSIFICATION.name}`, persona.user);
  const toggle = page
    .getByTestId(`tag-disable-toggle-${TAG.name}`)
    .getByRole('switch');

  await expect.element(toggle, { timeout: scaled(60_000) }).toBeVisible();

  return toggle;
};

describe('Classification tags', suiteTimeout(150_000), () => {
  test('a tag is disabled and enabled again from its switch', async () => {
    const { patches } = serveClassificationPage(ADMIN, CLASSIFICATION, [TAG]);
    const toggle = await openClassification(ADMIN);

    await expect.element(toggle).toBeChecked();

    await userEvent.click(page.getByTestId(`tag-disable-toggle-${TAG.name}`));

    await expect.element(toggle).not.toBeChecked();
    await expect.poll(() => patches).toHaveLength(1);

    await userEvent.click(page.getByTestId(`tag-disable-toggle-${TAG.name}`));

    await expect.element(toggle).toBeChecked();
    await expect
      .poll(() => patches)
      .toEqual([
        [{ op: 'replace', path: '/disabled', value: true }],
        [{ op: 'replace', path: '/disabled', value: false }],
      ]);
  });

  test('a tag switched on page 2 keeps the table on page 2', async () => {
    const tags = many(PAGE_SIZE_BASE + 1, (i) =>
      tagOf(CLASSIFICATION, `PwPagedTag${i}`, i)
    );
    const pageTwoTag = tags[PAGE_SIZE_BASE];
    const { patches, tagLists } = serveClassificationPage(
      ADMIN,
      CLASSIFICATION,
      tags
    );
    await renderApp(`/tags/${CLASSIFICATION.name}`, ADMIN.user);

    await expect
      .element(page.getByTestId(`tag-disable-toggle-${tags[0].name}`), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await userEvent.click(page.getByTestId('next'));
    const toggle = page
      .getByTestId(`tag-disable-toggle-${pageTwoTag.name}`)
      .getByRole('switch');

    await expect.element(toggle).toBeChecked();
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent('Page 2 of 2');

    const listedBefore = tagLists.length;
    await userEvent.click(
      page.getByTestId(`tag-disable-toggle-${pageTwoTag.name}`)
    );

    await expect.poll(() => patches).toHaveLength(1);
    // The refresh after the PATCH asks for page 2 again, not page 1
    await expect
      .poll(() => tagLists.slice(listedBefore).map((q) => q.get('after')))
      .toEqual([encodeCursor(PAGE_SIZE_BASE)]);
    await expect.element(toggle).not.toBeChecked();
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent('Page 2 of 2');
    await expect
      .element(page.getByTestId(`tag-disable-toggle-${tags[0].name}`))
      .not.toBeInTheDocument();
  });

  test('a disabled classification disables its tags’ switches', async () => {
    serveClassificationPage(ADMIN, { ...CLASSIFICATION, disabled: true }, [
      TAG,
    ]);
    const toggle = await openClassification(ADMIN);
    // The switch is also disabled until the classification's permissions,
    // fetched after it, arrive; only then does disabled mean the rule held.
    await networkIdle();

    await expect.element(toggle).toBeDisabled();
  });

  test('a role without EditAll sees the switch but cannot use it', async () => {
    serveClassificationPage(DATA_CONSUMER, CLASSIFICATION, [TAG]);
    const toggle = await openClassification(DATA_CONSUMER);
    // The switch is also disabled until the classification's permissions,
    // fetched after it, arrive; only then does disabled mean the rule held.
    await networkIdle();

    await expect.element(toggle).toBeDisabled();
  });

  test('a new tag is validated, then created with its domain', async () => {
    const { creates } = serveClassificationPage(ADMIN, CLASSIFICATION, [TAG]);
    await openClassification(ADMIN);
    const domain = DOMAINS[0];

    await userEvent.click(page.getByTestId('add-new-tag-button'));
    const form = page.getByTestId('tags-form');

    await expect.element(form).toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.element(page.getByText('Name is required')).toBeVisible();
    await expect
      .element(page.getByText('Description is required'))
      .toBeVisible();

    await userEvent.fill(
      form.getByTestId('name').getByRole('textbox'),
      'PwNewTag'
    );
    await userEvent.fill(
      form.getByTestId('displayName').getByRole('textbox'),
      'PW New Tag'
    );
    await userEvent.fill(
      form.getByCSS('.om-block-editor[contenteditable="true"]'),
      'This is the PlaywrightTag'
    );
    const domainInput = form.getByTestId('domain-select').getByRole('combobox');
    await userEvent.click(domainInput);
    await userEvent.fill(domainInput, domain.displayName ?? domain.name);
    await userEvent.click(
      page.getByRole('option', { name: domain.displayName ?? domain.name })
    );
    // The autocomplete keeps its listbox open on a pick; close it first.
    await userEvent.click(page.getByTestId('drawer-heading'));

    await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Save' }));

    await expect.poll(() => creates).toHaveLength(1);

    expect(creates[0]).toEqual(
      expect.objectContaining({
        name: 'PwNewTag',
        displayName: 'PW New Tag',
        classification: CLASSIFICATION.fullyQualifiedName,
        domains: [domain.fullyQualifiedName],
      })
    );
  });
});
