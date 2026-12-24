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
import { EntityField } from '../../constants/Feeds.constants';
import { EntityType } from '../../enums/entity.enum';
import { EntityData } from '../../pages/TasksPage/TasksPage.interface';
import {
  TaskAssigneeDefaultSource,
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
} from './TaskRequestDrawer.interface';
import {
  getDefaultTaskAssignees,
  getDescriptionChange,
  getDescriptionDiffParts,
  getDescriptionPayloadFields,
  getTargetDescription,
  getTaskTargetSummary,
  hasVisiblePayloadFields,
  hideDescriptionPayloadFields,
} from './TaskRequestDrawer.utils';

jest.mock('../../utils/TaskEntityFetchUtils', () => ({
  getBreadCrumbList: jest
    .fn()
    .mockReturnValue([
      { name: 'sample_data' },
      { name: 'ecommerce_db' },
      { name: 'shopify' },
      { name: 'dim_customer' },
    ]),
}));

jest.mock('../../utils/EntityIconUtils', () => ({
  getEntityIcon: jest.fn((type: string) => `icon-${type}`),
}));

jest.mock('../../utils/EntityUtilClassBase', () => ({
  getFormattedEntityType: jest.fn((type: string) => `formatted-${type}`),
}));

const user = (id: string) => ({ id, type: 'user', name: id });

const table = {
  id: 'table-id',
  name: 'dim_customer',
  description: 'Customer table',
  columns: [
    { name: 'customer_id', description: 'Customer key' },
    {
      name: 'address',
      description: '',
      children: [{ name: 'city', description: 'City name' }],
    },
  ],
} as unknown as EntityData;

const tableTarget: TaskRequestTarget = {
  kind: TaskRequestKind.Description,
  mode: TaskRequestMode.Update,
  entityType: EntityType.TABLE,
  entityFqn: 'sample_data.ecommerce_db.shopify.dim_customer',
};

const columnTarget = (value: string): TaskRequestTarget => ({
  ...tableTarget,
  field: EntityField.COLUMNS,
  value,
});

describe('TaskRequestDrawer utils', () => {
  describe('getTaskTargetSummary', () => {
    it('summarises the entity itself with its parents as the path', () => {
      expect(getTaskTargetSummary(tableTarget, table)).toEqual({
        name: 'dim_customer',
        path: 'sample_data · ecommerce_db · shopify',
        kindLabel: `formatted-${EntityType.TABLE}`,
        icon: `icon-${EntityType.TABLE}`,
      });
    });

    it('summarises a nested column with the full entity path', () => {
      expect(getTaskTargetSummary(columnTarget('address.city'), table)).toEqual(
        {
          name: 'address.city',
          path: 'sample_data · ecommerce_db · shopify · dim_customer',
          kindLabel: 'label.column',
          icon: `icon-${EntityType.TABLE_COLUMN}`,
        }
      );
    });

    it('labels a non-column field as a field', () => {
      expect(
        getTaskTargetSummary(
          { ...columnTarget('chart'), field: EntityField.CHARTS },
          table
        ).kindLabel
      ).toBe('label.field');
    });
  });

  describe('getTargetDescription', () => {
    it('reads the entity description', () => {
      expect(getTargetDescription(tableTarget, table)).toBe('Customer table');
    });

    it('reads a nested column description', () => {
      expect(getTargetDescription(columnTarget('address.city'), table)).toBe(
        'City name'
      );
    });

    it('returns an empty description for an unknown column', () => {
      expect(getTargetDescription(columnTarget('missing'), table)).toBe('');
    });
  });

  describe('getDefaultTaskAssignees', () => {
    it('prefers reviewers and leaves the current user out', () => {
      const result = getDefaultTaskAssignees(
        {
          ...table,
          reviewers: [user('reviewer'), user('me')],
          owners: [user('owner')],
        } as EntityData,
        'me'
      );

      expect(result.source).toBe(TaskAssigneeDefaultSource.Reviewers);
      expect(result.assignees.map(({ value }) => value)).toEqual(['reviewer']);
    });

    it('falls back to owners', () => {
      const result = getDefaultTaskAssignees(
        { ...table, owners: [user('owner')] } as EntityData,
        'me'
      );

      expect(result.source).toBe(TaskAssigneeDefaultSource.Owners);
      expect(result.assignees.map(({ value }) => value)).toEqual(['owner']);
    });

    it('reports no default when the entity has no owners or reviewers', () => {
      expect(getDefaultTaskAssignees(table, 'me')).toEqual({
        source: TaskAssigneeDefaultSource.None,
        assignees: [],
      });
    });
  });

  describe('description payload fields', () => {
    const uiSchema = {
      'ui:editablePayload': {
        fieldPathField: 'path',
        currentValueField: 'oldText',
        editedValueField: 'newText',
      },
      newText: { 'ui:widget': 'descriptionTabs' },
    };

    it('uses the schema field names and falls back to the defaults', () => {
      expect(getDescriptionPayloadFields(uiSchema)).toEqual({
        fieldPathField: 'path',
        currentValueField: 'oldText',
        editedValueField: 'newText',
      });
      expect(getDescriptionPayloadFields()).toEqual({
        fieldPathField: 'fieldPath',
        currentValueField: 'currentDescription',
        editedValueField: 'newDescription',
      });
    });

    it('hides the fields the drawer renders and keeps the rest of the ui schema', () => {
      expect(hideDescriptionPayloadFields(uiSchema)).toEqual({
        ...uiSchema,
        path: { 'ui:widget': 'hidden' },
        oldText: { 'ui:widget': 'hidden' },
        newText: { 'ui:widget': 'hidden' },
      });
    });

    it('finds the schema fields left to render', () => {
      const schema = {
        properties: { path: {}, oldText: {}, newText: {}, reason: {} },
      };
      const hidden = hideDescriptionPayloadFields(uiSchema);

      expect(hasVisiblePayloadFields(schema, hidden)).toBe(true);
      expect(
        hasVisiblePayloadFields(
          { properties: { path: {}, oldText: {}, newText: {} } },
          hidden
        )
      ).toBe(false);
      expect(hasVisiblePayloadFields(undefined, hidden)).toBe(false);
    });
  });

  describe('getDescriptionChange', () => {
    const change = (current: string, proposed: string) =>
      getDescriptionChange(
        current,
        proposed,
        getDescriptionDiffParts(current, proposed)
      );

    it('counts added and removed words', () => {
      expect(
        change('Customer key for orders', 'Unique customer key for orders')
      ).toEqual({ added: 2, removed: 1, isChanged: true, isFormatOnly: false });
    });

    it('reports no change for the same text', () => {
      expect(change('Customer key', 'Customer key')).toEqual({
        added: 0,
        removed: 0,
        isChanged: false,
        isFormatOnly: false,
      });
    });

    it('reports a formatting-only change', () => {
      expect(change('Customer key', '**Customer** key')).toEqual({
        added: 0,
        removed: 0,
        isChanged: true,
        isFormatOnly: true,
      });
    });

    it('treats whitespace-only edits as unchanged', () => {
      expect(change('Customer key', 'Customer  key ').isChanged).toBe(false);
    });
  });
});
