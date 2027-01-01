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
import { Chart } from '../../generated/entity/data/chart';
import { TagLabel, TagSource } from '../../generated/type/tagLabel';
import { EntityData } from '../../pages/TasksPage/TasksPage.interface';
import {
  TaskAssigneeDefaultSource,
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
} from './TaskRequestDrawer.interface';
import {
  buildTaskRequestPayload,
  getDefaultTaskAssignees,
  getDescriptionChange,
  getDescriptionDiffParts,
  getInitialFormValues,
  getTagChange,
  getTargetValues,
  getTaskTargetSummary,
  hasVisiblePayloadFields,
  hideTaskPayloadFields,
  isEditableTaskTag,
  isTagChanged,
  needsChartData,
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

const tag = (tagFQN: string, source = TagSource.Classification): TagLabel =>
  ({ tagFQN, source } as TagLabel);

const PII = tag('PII.Sensitive');
const PERSONAL = tag('PersonalData.Personal');
const TIER = tag('Tier.Tier1');
const GOLD = tag('Certification.Gold');
const TERM = tag('Business.Revenue', TagSource.Glossary);

const table = {
  id: 'table-id',
  name: 'dim_customer',
  description: 'Customer table',
  tags: [PII, TIER],
  columns: [
    { name: 'customer_id', description: 'Customer key' },
    {
      name: 'address',
      description: '',
      children: [
        {
          name: 'city',
          fullyQualifiedName:
            'sample_data.ecommerce_db.shopify.dim_customer.address.city',
          description: 'City name',
          tags: [PERSONAL],
        },
      ],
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

  describe('getTargetValues', () => {
    it('reads the entity description and tags, with no field FQN', () => {
      const values = getTargetValues(tableTarget, {
        ...table,
        fullyQualifiedName: tableTarget.entityFqn,
      } as EntityData);

      expect(values).toEqual({
        description: 'Customer table',
        tags: [PII, TIER],
      });
      expect(values.fieldFqn).toBeUndefined();
    });

    it('reads a nested column description, tags and FQN', () => {
      expect(getTargetValues(columnTarget('address.city'), table)).toEqual({
        description: 'City name',
        tags: [PERSONAL],
        fieldFqn: 'sample_data.ecommerce_db.shopify.dim_customer.address.city',
      });
    });

    it('returns empty values for an unknown column', () => {
      expect(getTargetValues(columnTarget('missing'), table)).toEqual({
        description: '',
        tags: [],
      });
    });

    it('reads a dashboard chart tags from the fetched charts', () => {
      const dashboard = {
        name: 'sales',
        charts: [{ name: 'revenue', description: 'Revenue chart' }],
      } as unknown as EntityData;
      const charts = [{ name: 'revenue', tags: [PII] }] as Chart[];

      expect(
        getTargetValues(
          {
            ...tableTarget,
            kind: TaskRequestKind.Tags,
            entityType: EntityType.DASHBOARD,
            field: EntityField.CHARTS,
            value: 'revenue',
          },
          dashboard,
          charts
        )
      ).toEqual({ description: 'Revenue chart', tags: [PII] });
    });
  });

  describe('needsChartData', () => {
    const chartTarget: TaskRequestTarget = {
      ...tableTarget,
      kind: TaskRequestKind.Tags,
      entityType: EntityType.DASHBOARD,
      field: EntityField.CHARTS,
      value: 'revenue',
    };

    it('waits for the charts only for a dashboard chart tag task', () => {
      expect(needsChartData(chartTarget)).toBe(true);
      expect(
        needsChartData({ ...chartTarget, kind: TaskRequestKind.Description })
      ).toBe(false);
      expect(needsChartData({ ...chartTarget, field: undefined })).toBe(false);
      expect(
        needsChartData({ ...chartTarget, entityType: EntityType.TABLE })
      ).toBe(false);
    });
  });

  describe('getInitialFormValues', () => {
    const current = { description: 'Customer table', tags: [PII] };
    const assignees = [{ label: 'Aaron', value: 'aaron', type: 'user' }];

    it('starts an update from the current values', () => {
      expect(
        getInitialFormValues(TaskRequestMode.Update, current, assignees)
      ).toEqual({ assignees, newDescription: 'Customer table', tags: [PII] });
    });

    it('starts a request empty', () => {
      expect(
        getInitialFormValues(TaskRequestMode.Request, current, assignees)
      ).toEqual({ assignees, newDescription: '', tags: [] });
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

  describe('hideTaskPayloadFields', () => {
    const uiSchema = {
      'ui:editablePayload': {
        fieldPathField: 'path',
        currentValueField: 'oldText',
        editedValueField: 'newText',
      },
      newText: { 'ui:widget': 'descriptionTabs' },
    };

    it('hides the description fields the drawer renders and keeps the rest of the ui schema', () => {
      expect(
        hideTaskPayloadFields(TaskRequestKind.Description, uiSchema)
      ).toEqual({
        ...uiSchema,
        path: { 'ui:widget': 'hidden' },
        oldText: { 'ui:widget': 'hidden' },
        newText: { 'ui:widget': 'hidden' },
      });
    });

    it('hides the default tag fields', () => {
      expect(hideTaskPayloadFields(TaskRequestKind.Tags)).toEqual({
        fieldPath: { 'ui:widget': 'hidden' },
        currentTags: { 'ui:widget': 'hidden' },
        tagsToAdd: { 'ui:widget': 'hidden' },
        tagsToRemove: { 'ui:widget': 'hidden' },
      });
    });

    it('finds the schema fields left to render', () => {
      const schema = {
        properties: { path: {}, oldText: {}, newText: {}, reason: {} },
      };
      const hidden = hideTaskPayloadFields(
        TaskRequestKind.Description,
        uiSchema
      );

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

  describe('tag changes', () => {
    it('leaves tier, certification and glossary terms out of the editable tags', () => {
      expect([PII, TIER, GOLD, TERM].filter(isEditableTaskTag)).toEqual([PII]);
    });

    it('compares tag sets by FQN', () => {
      const change = getTagChange([PII, TIER], [{ ...TIER }, PERSONAL]);

      expect(change).toEqual({ added: [PERSONAL], removed: [PII] });
      expect(isTagChanged(change)).toBe(true);
      expect(isTagChanged(getTagChange([PII], [{ ...PII }]))).toBe(false);
    });
  });

  describe('buildTaskRequestPayload', () => {
    const proposed = { newDescription: '', tags: [] as TagLabel[] };
    const current = { description: 'Customer table', tags: [PII, TIER] };

    it('fills the description fields the schema names', () => {
      expect(
        buildTaskRequestPayload({
          target: columnTarget('address.city'),
          current: { description: 'City name', tags: [] },
          proposed: { ...proposed, newDescription: 'Town name' },
          uiSchema: {
            'ui:editablePayload': {
              fieldPathField: 'path',
              currentValueField: 'oldText',
              editedValueField: 'newText',
            },
          },
        })
      ).toEqual({
        path: 'columns.address.city.description',
        oldText: 'City name',
        newText: 'Town name',
      });
    });

    it('sends an empty suggestion when the description editor is blank', () => {
      expect(
        buildTaskRequestPayload({
          target: { ...tableTarget, mode: TaskRequestMode.Request },
          current: { description: '', tags: [] },
          proposed: { ...proposed, newDescription: '<p></p>' },
        })
      ).toEqual({
        fieldPath: 'description',
        currentDescription: '',
        newDescription: '',
      });
    });

    it('requests tags from no current tags', () => {
      expect(
        buildTaskRequestPayload({
          target: {
            ...tableTarget,
            kind: TaskRequestKind.Tags,
            mode: TaskRequestMode.Request,
          },
          current,
          proposed: { ...proposed, tags: [PERSONAL] },
        })
      ).toEqual({
        fieldPath: 'tags',
        currentTags: [],
        tagsToAdd: [PERSONAL],
        tagsToRemove: [],
        operation: 'Add',
      });
    });

    it('proposes a whole tag set as an update of the current tags', () => {
      expect(
        buildTaskRequestPayload({
          target: {
            ...columnTarget('address.city'),
            kind: TaskRequestKind.Tags,
          },
          current,
          proposed: { ...proposed, tags: [TIER, PERSONAL] },
        })
      ).toEqual({
        fieldPath: 'columns.address.city.tags',
        currentTags: [PII, TIER],
        tagsToAdd: [PERSONAL],
        tagsToRemove: [PII],
        operation: 'Replace',
      });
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
