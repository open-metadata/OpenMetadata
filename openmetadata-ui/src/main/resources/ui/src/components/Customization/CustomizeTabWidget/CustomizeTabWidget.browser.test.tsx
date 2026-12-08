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
 * Persona customization of an entity tab: widgets dragged on the tab grid can
 * be placed side by side (open-metadata/openmetadata-collate#9224). Real grid,
 * real widgets, real drag; only the network is mocked.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DetailPageWidgetKeys } from '../../../enums/CustomizeDetailPage.enum';
import { Page, PageType, Tab } from '../../../generated/system/ui/page';
import { WidgetConfig } from '../../../interface/customization.interface';
import { useCustomizeStore } from '../../../pages/CustomizablePage/CustomizeStore';
// Registers the getByCSS locator.
import '../../../test/browser/entity-matrix/entityMatrix';
import {
  propertyOf,
  serveEntityType,
} from '../../../test/browser/fixtures/customProperties';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';
import { CustomizeTabWidget } from './CustomizeTabWidget';

const TAB_ID = 'custom-tab';
const FIRST = `${DetailPageWidgetKeys.CUSTOM_PROPERTIES}-1`;
const SECOND = `${DetailPageWidgetKeys.CUSTOM_PROPERTIES}-2`;

const halfWidth = (i: string, y: number): WidgetConfig => ({
  i,
  x: 0,
  y,
  w: 4,
  h: 2,
  config: { displayMode: 'all', size: 'large' },
});

const mountTab = (layout: WidgetConfig[]) => {
  useCustomizeStore.setState({
    currentPageType: PageType.Table,
    currentPage: {
      pageType: PageType.Table,
      tabs: [{ id: TAB_ID, name: 'Grouped', editable: true, layout } as Tab],
    } as Page,
  });

  return renderWithApp(<CustomizeTabWidget />, {
    url: '/customize',
    path: '/customize',
  });
};

const storedWidget = (i: string) =>
  (
    useCustomizeStore
      .getState()
      .currentPage?.tabs?.find(({ id }) => id === TAB_ID)
      ?.layout as WidgetConfig[]
  ).find((widget) => widget.i === i);

const gridItem = (i: string) => page.getByCSS(`[id="${i}"]`);

// The left panel nests its own .grid-container; the tab's grid comes first.
const tabGrid = () => page.getByCSS('.grid-container').first();

/** Drags `i` by its handle so the widget's left edge lands `columns` in from the grid's left. */
const dragToColumn = async (i: string, columns: number, top: number) => {
  const grid = tabGrid();
  const handle = gridItem(i).getByTestId('drag-widget-button');
  const handleBox = handle.element().getBoundingClientRect();
  const itemBox = gridItem(i).element().getBoundingClientRect();
  const gridBox = grid.element().getBoundingClientRect();

  await userEvent.dragAndDrop(handle, grid, {
    targetPosition: {
      x: (gridBox.width * columns) / 8 + (handleBox.left - itemBox.left) + 8,
      y: top + (handleBox.top - itemBox.top) + 8,
    },
  });
};

describe('Customize tab › widget placement', suiteTimeout(120_000), () => {
  beforeEach(() => {
    serveEntityType('table', [propertyOf('string')]);
  });

  test(
    'places a half-width widget beside another on a tab without a left panel',
    async () => {
      mountTab([halfWidth(FIRST, 0), halfWidth(SECOND, 2)]);

      await expect
        .element(gridItem(SECOND).getByTestId('drag-widget-button'))
        .toBeVisible();

      await dragToColumn(SECOND, 4, 0);

      await expect
        .poll(() => storedWidget(SECOND))
        .toMatchObject({
          x: 4,
          y: 0,
        });

      const first = gridItem(FIRST).element().getBoundingClientRect();
      const second = gridItem(SECOND).element().getBoundingClientRect();

      expect(second.left).toBeGreaterThan(first.right);
      expect(second.top).toBe(first.top);
    },
    scaled(90_000)
  );

  test(
    'moves a widget below the left panel sideways',
    async () => {
      const leftPanel: WidgetConfig = {
        i: DetailPageWidgetKeys.LEFT_PANEL,
        x: 0,
        y: 0,
        w: 6,
        h: 2,
        static: true,
        children: [
          {
            i: DetailPageWidgetKeys.DESCRIPTION,
            x: 0,
            y: 0,
            w: 1,
            h: 2,
          },
        ],
      };
      mountTab([leftPanel, halfWidth(FIRST, 2)]);

      await expect
        .element(gridItem(FIRST).getByTestId('drag-widget-button'))
        .toBeVisible();
      // LeftPanelContainer is lazy: measure only once its nested grid has mounted.
      await expect
        .element(gridItem(DetailPageWidgetKeys.DESCRIPTION))
        .toBeVisible();

      const panelBottom = gridItem(DetailPageWidgetKeys.LEFT_PANEL)
        .element()
        .getBoundingClientRect().bottom;
      const gridTop = tabGrid().element().getBoundingClientRect().top;

      await dragToColumn(FIRST, 4, panelBottom - gridTop + 16);

      await expect.poll(() => storedWidget(FIRST)?.x).toBe(4);
    },
    scaled(90_000)
  );
});
