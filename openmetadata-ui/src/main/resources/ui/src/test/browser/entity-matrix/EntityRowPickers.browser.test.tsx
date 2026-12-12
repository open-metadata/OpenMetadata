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
 * `Tag and Glossary Selector should close vice versa` of
 * playwright/e2e/Pages/Entity.spec.ts for the pages whose rows sit on the
 * first tab (a dashboard's charts, a container's and a worksheet's columns):
 * opening a row's glossary picker closes its tag picker, and the other way
 * round. The pages with a children tab run it in `EntityColumnPanel.*`.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataType as ContainerDataType } from '../../../generated/entity/data/container';
import { DataType as WorksheetDataType } from '../../../generated/entity/data/worksheet';
import { makeChart } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  mountEntityPage,
  PageConfig,
} from './entityMatrix';

const CHART = makeChart();

/** The page's first row, added to the entity the matrix serves. */
const ROWS: Partial<
  Record<
    EntityLabel,
    {
      rowId: string;
      add: (entity: EntityLike) => EntityLike;
      serve?: () => void;
    }
  >
> = {
  Dashboard: {
    rowId: CHART.fullyQualifiedName ?? '',
    add: (entity) => ({
      ...entity,
      charts: [
        {
          id: CHART.id,
          type: 'chart',
          name: CHART.name,
          fullyQualifiedName: CHART.fullyQualifiedName,
        },
      ],
    }),
    // The charts table reads each chart by id.
    serve: () =>
      worker.use(
        http.get(`/api/v1/charts/${CHART.id}`, () => HttpResponse.json(CHART))
      ),
  },
  Container: {
    rowId: 'pw_storage_service.pw_container.order_id',
    add: (entity) => ({
      ...entity,
      dataModel: {
        isPartitioned: false,
        columns: [
          {
            name: 'order_id',
            dataType: ContainerDataType.String,
            fullyQualifiedName: 'pw_storage_service.pw_container.order_id',
            tags: [],
          },
        ],
      },
    }),
  },
  Worksheet: {
    rowId: 'pw_drive_service.pw_spreadsheet.pw_worksheet.order_id',
    add: (entity) => ({
      ...entity,
      columns: [
        {
          name: 'order_id',
          dataType: WorksheetDataType.String,
          fullyQualifiedName:
            'pw_drive_service.pw_spreadsheet.pw_worksheet.order_id',
          tags: [],
        },
      ],
    }),
  },
};

describe.each(Object.keys(ROWS) as EntityLabel[])(
  'Admin on a %s row',
  suiteTimeout(60_000),
  (label) => {
    const { rowId, add, serve } = ROWS[label] ?? {
      rowId: '',
      add: (entity: EntityLike) => entity,
    };
    const base = entityConfig(label);
    const config: PageConfig = {
      ...base,
      make: () => add(base.make()),
      serveExtras: (server) => {
        serve?.();

        return base.serveExtras(server);
      },
    };

    test(
      'tag and glossary pickers close each other',
      async () => {
        await mountEntityPage(config, ADMIN);
        const row = page.getByCSS(`[data-row-key="${rowId}"]`);
        const tagPicker = page.getByTestId('classification-tag-picker-popover');
        const glossaryPicker = page.getByTestId('glossary-term-picker-popover');
        const openTags = () =>
          userEvent.click(
            row.getByTestId('tags-container').getByTestId('add-tag')
          );

        await openTags();

        await expect.element(tagPicker).toBeVisible();
        await expect.element(glossaryPicker).not.toBeInTheDocument();

        await userEvent.click(
          row.getByTestId('glossary-container').getByTestId('add-tag')
        );

        await expect.element(glossaryPicker).toBeVisible();
        await expect.element(tagPicker).not.toBeInTheDocument();

        await openTags();

        await expect.element(tagPicker).toBeVisible();
        await expect.element(glossaryPicker).not.toBeInTheDocument();
      },
      scaled(90_000)
    );
  }
);
