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
 * A persona's Table page layout in the customize editor: a Custom Properties
 * widget added to a new tab with its own title, its cards sized and reordered in place, and the
 * Custom Properties tab's cards resized. Each arrangement survives a save and
 * reopening the editor, and a style round trip in the widget's settings.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { worker } from '../msw';
import { closeToasts, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  PERSONA,
  PERSONA_USER,
  saveLayout,
  serveDocStore,
} from './customizePage';

const FIRST = customProperty('string', 'cpWidgetFirst');
const SECOND = customProperty('integer', 'cpWidgetSecond');
const TAB = 'CP Widgets';
const WIDGET_TITLE = 'Key Personnel';

const tabCard = () => page.getByTestId('customize-tab-card');
const sizeTab = (name: string, label: 'Small' | 'Large') =>
  page
    .getByTestId(`layout-item-${name}-size`)
    .getByRole('tab', { name: label });
const layoutOrder = () =>
  [...page.getByTestId('custom-property-layout-editor').element().children].map(
    (item) => item.getAttribute('data-testid')
  );

const serve = (properties = [FIRST, SECOND]) => {
  const store = serveDocStore();
  serveEntityType('table', properties);
  worker.use(
    // The editor previews the widgets on a placeholder table.
    http.get(/\/api\/v1\/.+\/name\/[^/]+\/columns$/, () =>
      HttpResponse.json({ code: 404 }, { status: 404 })
    )
  );

  return store;
};

/** Opens the persona's Table layout; reopening it reads the saved document. */
const openEditor = async () => {
  const screen = await renderWithToasts(
    `/customize-page/${PERSONA.fullyQualifiedName}/Table`,
    PERSONA_USER
  );

  await expect.element(tabCard(), { timeout: scaled(60_000) }).toBeVisible();

  return screen;
};

const reopenEditor = async (screen: Awaited<ReturnType<typeof openEditor>>) => {
  await screen.unmount();
  closeToasts();

  return openEditor();
};

const editTabWidgets = async (tab: string) => {
  await userEvent.click(tabCard().getByTestId(`tab-${tab}`));
  await userEvent.click(page.getByRole('menuitem', { name: 'Edit Widgets' }));
};

const expectSelected = (tab: ReturnType<typeof sizeTab>) =>
  expect.element(tab).toHaveAttribute('aria-selected', 'true');

describe('Custom Properties persona widget', suiteTimeout(180_000), () => {
  afterEach(closeToasts);

  test('adds a full-width widget and arranges its cards in place', async () => {
    const store = serve();
    let screen = await openEditor();

    await userEvent.click(page.getByRole('button', { name: 'Add tab' }));
    await userEvent.fill(page.getByTestId('add-tab-input'), TAB);
    await userEvent.click(
      page.getByRole('dialog').getByRole('button', { name: 'Add', exact: true })
    );

    // A click while the dialog animates out can be lost on the editor.
    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
    await expect.element(tabCard().getByTestId(`tab-${TAB}`)).toBeVisible();

    await userEvent.click(
      page
        .getByTestId('ExtraWidget.EmptyWidgetPlaceholder')
        .getByTestId('add-widget-button')
    );
    const dialog = page.getByTestId('add-widget-modal');
    const checkbox = (name: string) =>
      dialog
        .getByTestId(`custom-property-checkbox-${name}`)
        .getByRole('checkbox');
    await userEvent.click(dialog.getByTestId('Custom Properties-widget'));

    await expect
      .element(dialog.getByTestId('add-widget-button'))
      .toBeDisabled();
    await expect
      .element(dialog.getByTestId('custom-property-picker-search'))
      .toBeDisabled();

    await userEvent.click(dialog.getByTestId('widget-style-fullWidth'));
    await userEvent.fill(
      dialog.getByTestId('custom-properties-widget-title'),
      WIDGET_TITLE
    );

    await expect
      .element(dialog.getByTestId('picker-tab-selected'))
      .toHaveAttribute('aria-selected', 'true');

    await userEvent.click(dialog.getByTestId('picker-tab-all'));

    for (const { name } of [FIRST, SECOND]) {
      await expect.element(checkbox(name)).toBeChecked();
    }

    await userEvent.click(dialog.getByTestId('picker-tab-selected'));
    await userEvent.click(dialog.getByTestId('picker-clear'));

    await expect
      .element(dialog.getByTestId('add-widget-button'))
      .toBeDisabled();

    for (const { name } of [FIRST, SECOND]) {
      await userEvent.fill(
        dialog.getByTestId('custom-property-picker-search'),
        name
      );
      await userEvent.click(
        dialog.getByTestId(`custom-property-checkbox-${name}`)
      );

      await expect.element(checkbox(name)).toBeChecked();
    }

    await expect
      .element(dialog.getByTestId('add-widget-summary'))
      .toHaveTextContent('2 properties · Full property');

    await userEvent.click(dialog.getByTestId('add-widget-button'));

    await expect.element(dialog).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('custom-properties-widget-style'))
      .toHaveTextContent('Full property');

    await userEvent.click(sizeTab(FIRST.name, 'Small'));

    await expectSelected(sizeTab(FIRST.name, 'Small'));

    await userEvent.dragAndDrop(
      page.getByTestId(`layout-item-${SECOND.name}-handle`),
      page.getByTestId(`layout-item-${FIRST.name}`),
      { targetPosition: { x: 8, y: 8 } }
    );

    await expect
      .poll(layoutOrder)
      .toEqual([`layout-item-${SECOND.name}`, `layout-item-${FIRST.name}`]);

    await saveLayout('created');
    screen = await reopenEditor(screen);
    await editTabWidgets(TAB);

    await expect.element(page.getByText(WIDGET_TITLE)).toBeVisible();

    await expectSelected(sizeTab(FIRST.name, 'Small'));
    await expectSelected(sizeTab(SECOND.name, 'Large'));

    await expect
      .poll(layoutOrder)
      .toEqual([`layout-item-${SECOND.name}`, `layout-item-${FIRST.name}`]);

    // fullWidth -> preview -> fullWidth must not flatten the half-width card.
    const styleRoundTrip = async (...styles: string[]) => {
      await userEvent.click(page.getByTestId('widget-settings-button'));
      const modal = page.getByTestId('custom-properties-widget-settings-modal');

      await expect.element(modal).toBeVisible();

      for (const style of styles) {
        await userEvent.click(modal.getByTestId(`widget-style-${style}`));
      }
      await userEvent.click(modal.getByTestId('save-widget-settings'));

      await expect.element(modal).not.toBeInTheDocument();
    };

    await styleRoundTrip('preview', 'fullWidth');

    await expectSelected(sizeTab(FIRST.name, 'Small'));

    // Saved in preview, reopened, then back to full width and saved again:
    // the half-width card survives both saves.
    await styleRoundTrip('preview');
    await saveLayout('updated');
    screen = await reopenEditor(screen);
    await editTabWidgets(TAB);
    await styleRoundTrip('fullWidth');
    await saveLayout('updated');
    await reopenEditor(screen);
    await editTabWidgets(TAB);

    await expectSelected(sizeTab(FIRST.name, 'Small'));
    await expectSelected(sizeTab(SECOND.name, 'Large'));

    expect(store.patches).toHaveLength(2);
  });

  test('resizes cards of the Custom Properties tab', async () => {
    serve([SECOND]);
    const screen = await openEditor();
    await editTabWidgets('custom_properties');

    await expect
      .element(page.getByTestId('custom-property-layout-editor'))
      .toBeVisible();

    await expectSelected(sizeTab(SECOND.name, 'Small'));

    await userEvent.click(sizeTab(SECOND.name, 'Large'));

    await expectSelected(sizeTab(SECOND.name, 'Large'));

    await saveLayout('created');
    await reopenEditor(screen);
    await editTabWidgets('custom_properties');

    await expectSelected(sizeTab(SECOND.name, 'Large'));
  });
});
