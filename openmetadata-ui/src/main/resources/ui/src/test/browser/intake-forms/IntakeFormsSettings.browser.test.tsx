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
 * The Intake Forms settings page (playwright/e2e/Pages/IntakeForm.spec.ts):
 * the designer's include and require checkboxes, the one-form-per-type menu,
 * toggling and deleting a form. What the server stores, refuses or prunes is
 * IntakeFormResourceIT's.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TargetEntityType } from '../../../generated/governance/intakeForm';
import { CustomProperty } from '../../../generated/type/customProperty';
import { networkIdle } from '../network';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  customField,
  DESIGNER_SCENARIOS,
  includeBox,
  intakeForm,
  IntakeFormsServer,
  lastWrite,
  openAddMenu,
  requireBox,
  serveIntakeForms,
  threeProperties,
} from './intakeForms';

const ROUTE = '/settings/governance/intake-forms';

const designer = () => page.getByTestId('intake-form-designer-modal');

const open = async (
  ...args: Parameters<typeof serveIntakeForms>
): Promise<IntakeFormsServer> => {
  const server = serveIntakeForms(...args);
  await renderWithToasts(ROUTE);

  await expect
    .element(page.getByTestId('add-intake-form'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();

  return server;
};

/** Waits out the slide-out's entry animation, so a click lands where it aims. */
const settled = () =>
  expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);

const openDesigner = async (
  item: Promise<ReturnType<typeof page.getByRole>>
) => {
  await userEvent.click(await item);

  await expect.element(designer()).toBeVisible();

  await settled();
};

const openEditor = async (entityType: string, firstProperty: string) => {
  await userEvent.click(page.getByTestId(`edit-${entityType}`));

  await expect.element(designer()).toBeVisible();
  await expect.element(includeBox(`extension.${firstProperty}`)).toBeVisible();

  await settled();
};

const submit = async (server: IntakeFormsServer, writes: number) => {
  await userEvent.click(page.getByTestId('intake-form-submit'));

  await expect
    .poll(() => server.posts.length + server.puts.length)
    .toBe(writes);
  await expect.element(designer()).not.toBeInTheDocument();

  // The modal closes before the list is refetched; editing the row before the
  // refetch lands would open the form as it was before this save.
  await networkIdle();
};

const path = (property: CustomProperty) => `extension.${property.name}`;

closeToastsAfterEach();

describe('Intake Forms settings page', suiteTimeout(180_000), () => {
  test('opens with its heading and the Add Intake Form menu', async () => {
    await open();

    await expect
      .element(page.getByRole('heading', { name: 'Intake Forms' }))
      .toBeVisible();
    await expect.element(page.getByTestId('intake-forms-empty')).toBeVisible();
  });

  test.each(DESIGNER_SCENARIOS)(
    'includes three custom properties and requires one for $label',
    async ({ entityType, label }) => {
      const properties = threeProperties(entityType);
      const server = await open([], { [entityType]: properties });

      await openDesigner(openAddMenu(label));

      await expect
        .element(
          page.getByRole('alert').filter({ hasText: /only one intake form/i })
        )
        .toBeVisible();

      for (const property of properties) {
        await userEvent.click(includeBox(path(property)));
      }
      await userEvent.click(requireBox(path(properties[0])));
      await submit(server, 1);

      expect(server.posts[0]).toEqual(
        expect.objectContaining({
          entityType,
          formFields: properties.map((property, index) =>
            expect.objectContaining({
              fieldPath: path(property),
              required: index === 0,
            })
          ),
        })
      );

      await expect.element(page.getByTestId(`row-${entityType}`)).toBeVisible();

      for (const property of properties) {
        await expect.element(page.getByText(path(property))).toBeVisible();
      }
    }
  );

  test.each(DESIGNER_SCENARIOS)(
    'removes included and required fields from the $label form',
    async ({ entityType }) => {
      const properties = threeProperties(entityType);
      const [first, second, third] = properties;
      const server = await open(
        [
          intakeForm(entityType, [
            customField(first.name, true),
            customField(second.name),
            customField(third.name),
          ]),
        ],
        { [entityType]: properties }
      );

      // Dropping an optional field keeps the required one.
      await openEditor(entityType, first.name);
      await userEvent.click(includeBox(path(second)));
      await submit(server, 1);

      expect(lastWrite(server).formFields).toEqual([
        expect.objectContaining({ fieldPath: path(first), required: true }),
        expect.objectContaining({ fieldPath: path(third), required: false }),
      ]);

      // Clearing Required keeps the field, now optional.
      await openEditor(entityType, first.name);
      await userEvent.click(requireBox(path(first)));
      await submit(server, 2);

      expect(lastWrite(server).formFields).toEqual([
        expect.objectContaining({ fieldPath: path(first), required: false }),
        expect.objectContaining({ fieldPath: path(third), required: false }),
      ]);

      // Unticking a required field's Include drops both states.
      await openEditor(entityType, first.name);
      await userEvent.click(requireBox(path(first)));
      await userEvent.click(includeBox(path(first)));
      await submit(server, 3);

      expect(lastWrite(server).formFields).toEqual([
        expect.objectContaining({ fieldPath: path(third), required: false }),
      ]);
      expect(lastWrite(server).requiredFields).toEqual([]);
    }
  );

  test('the Data Product option is disabled once a form exists', async () => {
    await open([intakeForm(TargetEntityType.DataProduct)]);

    const item = await openAddMenu('Data Product');

    await expect.element(item).toHaveTextContent(/already configured/i);
    await expect.element(item).toHaveAttribute('aria-disabled', 'true');
  });

  test('switching a form off patches only enabled', async () => {
    const form = intakeForm(TargetEntityType.DataProduct);
    const server = await open([form]);
    const toggle = page.getByTestId('toggle-dataProduct');

    await expect.element(toggle.getByRole('switch')).toBeChecked();

    await userEvent.click(toggle);

    await expect.element(toggle.getByRole('switch')).not.toBeChecked();

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/enabled', value: false }],
    ]);
  });

  test('deleting a form hard-deletes it and offers its type again', async () => {
    const form = intakeForm(TargetEntityType.DataProduct);
    const server = await open([form]);

    await userEvent.click(page.getByTestId('delete-dataProduct'));
    const dialog = page.getByRole('dialog');

    await expect.element(dialog).toBeVisible();

    await userEvent.click(dialog.getByRole('button', { name: 'Delete' }));

    await expect.element(dialog).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('row-dataProduct'))
      .not.toBeInTheDocument();

    expect(server.deletes).toEqual([`${form.id}?hardDelete=true`]);

    const item = await openAddMenu('Data Product');

    await expect.element(item).not.toHaveAttribute('aria-disabled', 'true');
  });

  test('cancelling the delete keeps the form', async () => {
    const server = await open([intakeForm(TargetEntityType.DataProduct)]);

    await userEvent.click(page.getByTestId('delete-dataProduct'));
    const dialog = page.getByRole('dialog');

    await expect.element(dialog).toBeVisible();

    await userEvent.click(dialog.getByRole('button', { name: 'Cancel' }));

    await expect.element(dialog).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('toggle-dataProduct').getByRole('switch'))
      .toBeChecked();
    expect(server.deletes).toEqual([]);

    const item = await openAddMenu('Data Product');

    await expect.element(item).toHaveAttribute('aria-disabled', 'true');
  });

  test('the designer offers no schema-required field', async () => {
    await open();

    await openDesigner(openAddMenu('Data Product'));

    for (const field of ['name', 'description', 'domains']) {
      await expect.element(requireBox(field)).not.toBeInTheDocument();
    }
    for (const field of ['dataProductType', 'displayName', 'visibility']) {
      await expect.element(requireBox(field)).toBeVisible();
    }
  });
});
