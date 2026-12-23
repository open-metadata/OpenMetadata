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
 * The Tags column filter on a topic's schema and a data model's columns asks
 * the server's column search for the matching fields, so a match on a page
 * that is not loaded is still listed and the paging counts every match.
 */
import { ReactNode } from 'react';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { GenericProvider } from '../../../components/Customization/GenericProvider/GenericProvider';
import ModelTab from '../../../components/Dashboard/DataModel/DataModels/ModelTab/ModelTab.component';
import TopicSchemaFields from '../../../components/Topic/TopicSchema/TopicSchema';
import { EntityType } from '../../../enums/entity.enum';
import { DashboardDataModel } from '../../../generated/entity/data/dashboardDataModel';
import { Topic } from '../../../generated/entity/data/topic';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { makeDashboardDataModel, makeTopic } from '../fixtures/dataAssets';
import { ColumnLike, serveColumns } from '../fixtures/table';
import { renderWithApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const PII_SENSITIVE = 'PII.Sensitive';
const TAGGED = ['field_051', 'field_058'];

const PII_LABEL: TagLabel = {
  tagFQN: PII_SENSITIVE,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

/** 60 fields; both tagged fields sit past the first page of 50. */
const makeFields = (parentFqn: string): ColumnLike[] =>
  Array.from({ length: 60 }, (_, i) => {
    const name = `field_${String(i + 1).padStart(3, '0')}`;

    return {
      name,
      dataType: 'STRING',
      fullyQualifiedName: `${parentFqn}.${name}`,
      tags: TAGGED.includes(name) ? [PII_LABEL] : [],
    } as ColumnLike;
  });

interface ChildFieldPage {
  label: string;
  parent: string;
  tableTestId: string;
  mount: () => {
    fqn: string;
    fields: ColumnLike[];
    element: ReactNode;
    path: string;
  };
}

const PERMISSIONS = { ...DEFAULT_ENTITY_PERMISSION, ViewAll: true };

const PAGES: ChildFieldPage[] = [
  {
    label: 'Topic schema',
    parent: 'topics',
    tableTestId: 'topic-schema-fields-table',
    mount: () => {
      const base = makeTopic();
      const fqn = base.fullyQualifiedName ?? '';
      const fields = makeFields(fqn);
      const topic = {
        ...base,
        messageSchema: {
          ...base.messageSchema,
          schemaFields: fields,
        },
      } as Topic;

      return {
        fqn,
        fields,
        path: '/topic/:fqn/*',
        element: (
          <GenericProvider<Topic>
            data={topic}
            permissions={PERMISSIONS}
            type={EntityType.TOPIC}
            onUpdate={async () => undefined}>
            <TopicSchemaFields />
          </GenericProvider>
        ),
      };
    },
  },
  {
    label: 'Data model columns',
    parent: 'dashboard/datamodels',
    tableTestId: 'data-model-column-table',
    mount: () => {
      const base = makeDashboardDataModel();
      const fqn = base.fullyQualifiedName ?? '';
      const fields = makeFields(fqn);
      const dataModel = { ...base, columns: fields } as DashboardDataModel;

      return {
        fqn,
        fields,
        path: '/dashboardDataModel/:fqn/*',
        element: (
          <GenericProvider<DashboardDataModel>
            data={dataModel}
            permissions={PERMISSIONS}
            type={EntityType.DASHBOARD_DATA_MODEL}
            onUpdate={async () => undefined}>
            <ModelTab />
          </GenericProvider>
        ),
      };
    },
  },
];

describe.each(PAGES)('$label tag filter', ({ parent, tableTestId, mount }) => {
  test(
    'asks the column search for the tagged fields across every page',
    suiteTimeout(90_000),
    async () => {
      const { fqn, fields: entityFields, element, path } = mount();
      const fields = serveColumns(parent, entityFields);
      const shownNames = () =>
        page
          .getByTestId(tableTestId)
          .getByRole('row')
          .elements()
          .slice(1)
          .map((row) => row.getAttribute('data-row-key')?.split('.').pop());
      renderWithApp(element, { url: `/${path.split('/')[1]}/${fqn}`, path });

      await expect
        .element(page.getByText('field_001'), { timeout: scaled(60_000) })
        .toBeVisible();

      await userEvent.click(
        page
          .getByRole('columnheader', { name: /^Tags\b/ })
          .getByTestId('filter-icon')
      );
      await userEvent.click(
        page
          .getByTestId('filter-dropdown')
          .getByText('PII Sensitive', { exact: true })
      );

      await expect.poll(shownNames).toEqual(TAGGED);

      const search = fields.searches.at(-1);

      expect(search?.get('tags')).toBe(PII_SENSITIVE);
      expect(search?.get('offset')).toBe('0');
    }
  );
});
