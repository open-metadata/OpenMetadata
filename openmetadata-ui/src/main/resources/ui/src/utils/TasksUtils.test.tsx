/*
 *  Copyright 2023 Collate.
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

import { act } from '@testing-library/react';
import { EntityType } from '../enums/entity.enum';
import { Glossary } from '../generated/entity/data/glossary';
import { DataType, Table } from '../generated/entity/data/table';
import { mockTableData } from '../mocks/TableVersion.mock';
import { MOCK_ASSIGNEE_DATA } from '../mocks/Task.mock';
import { getUserAndTeamSearch } from '../rest/miscAPI';
import {
  TaskCategory,
  TaskEntityStatus,
  TaskEntityType,
  TaskPriority,
} from '../rest/tasksAPI';
import { fetchOptions } from './TaskAssigneeUtils';
import { buildTaskFieldPath } from './TaskFieldPathUtils';
import {
  getEntityTableName,
  getEntityTaskTarget,
  getTaskAssignee,
  getTaskEntityFQN,
  getTaskMessage,
} from './TaskFieldUtils';
import {
  getTaskDisplayId,
  isTaskPendingFurtherApproval,
  isTaskTerminalStatus,
} from './TaskNavigationUtils';
import { getNormalizedTaskPayload } from './TaskPayloadUtils';

jest.mock('../rest/miscAPI', () => ({
  getUserAndTeamSearch: jest
    .fn()
    .mockImplementation(() => Promise.resolve(MOCK_ASSIGNEE_DATA)),
}));

describe('Tests for DataAssetsHeaderUtils', () => {
  it('function getEntityTableName should return name if no data found', () => {
    const entityName = getEntityTableName(
      EntityType.TABLE,
      'data_test_id',
      mockTableData
    );

    expect(entityName).toEqual('data_test_id');
  });

  it('function getEntityTableName should return name if it contains dot in it name', () => {
    const entityName = getEntityTableName(
      EntityType.TABLE,
      'data.test_id',
      mockTableData
    );

    expect(entityName).toEqual('data.test_id');
  });

  it('function getEntityTableName should return name if entity type not found', () => {
    const entityName = getEntityTableName(
      EntityType.DATABASE_SERVICE,
      'cyber_test',
      mockTableData
    );

    expect(entityName).toEqual('cyber_test');
  });

  it('function getEntityTableName should return entity display name for all entities', () => {
    const entityTableName = getEntityTableName(
      EntityType.TABLE,
      'shop_id',
      mockTableData
    );

    expect(entityTableName).toEqual('Shop Id Customer');
  });
});

const taskTagMessage = {
  value: null,
  entityType: EntityType.TABLE,
  entityData: mockTableData,
  field: null,
  startMessage: 'Request Tag',
};

const taskDescriptionMessage = {
  ...taskTagMessage,
  startMessage: 'Request Description',
};

describe('Tests for getTaskMessage', () => {
  it('function getTaskMessage should return task message for tags', () => {
    // entity request task message
    const requestTagsEntityMessage = getTaskMessage(taskTagMessage);

    expect(requestTagsEntityMessage).toEqual(
      'Request Tag for table raw_product_catalog '
    );

    // entity request column message
    const requestTagsEntityColumnMessage = getTaskMessage({
      ...taskTagMessage,
      value: 'order_id',
      field: 'columns',
    });

    expect(requestTagsEntityColumnMessage).toEqual(
      'Request Tag for table raw_product_catalog columns/order_id'
    );

    // entity update task message
    const updateTagsEntityMessage = getTaskMessage({
      ...taskTagMessage,
      startMessage: 'Update Tag',
    });

    expect(updateTagsEntityMessage).toEqual(
      'Update Tag for table raw_product_catalog '
    );

    // entity update column message
    const updateTagsEntityColumnMessage = getTaskMessage({
      ...taskTagMessage,
      value: 'order_id',
      field: 'columns',
      startMessage: 'Update Tag',
    });

    expect(updateTagsEntityColumnMessage).toEqual(
      'Update Tag for table raw_product_catalog columns/order_id'
    );
  });

  it('function getTaskMessage should return task message for description', () => {
    // entity request task message
    const requestDescriptionEntityMessage = getTaskMessage(
      taskDescriptionMessage
    );

    expect(requestDescriptionEntityMessage).toEqual(
      'Request Description for table raw_product_catalog '
    );

    // entity request column message
    const requestDescriptionEntityColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      value: 'order_id',
      field: 'columns',
    });

    expect(requestDescriptionEntityColumnMessage).toEqual(
      'Request Description for table raw_product_catalog columns/order_id'
    );

    // entity update task message
    const updateDescriptionEntityMessage = getTaskMessage({
      ...taskDescriptionMessage,
      startMessage: 'Update Description',
    });

    expect(updateDescriptionEntityMessage).toEqual(
      'Update Description for table raw_product_catalog '
    );

    // entity update column message
    const updateDescriptionEntityColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      value: 'order_id',
      field: 'columns',
      startMessage: 'Update Description',
    });

    expect(updateDescriptionEntityColumnMessage).toEqual(
      'Update Description for table raw_product_catalog columns/order_id'
    );
  });

  it('function getTaskMessage should name a dotted or nested column without quotes', () => {
    // The task page wraps a dotted path in quotes; a column whose own name
    // has a dot keeps its quotes inside that wrap.
    const dottedColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      value: '""order.no""',
      field: 'columns',
    });
    const nestedColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      value: '"address.city"',
      field: 'columns',
    });
    const dottedChildMessage = getTaskMessage({
      ...taskDescriptionMessage,
      value: '"address."zip.code""',
      field: 'columns',
    });

    expect(dottedColumnMessage).toEqual(
      'Request Description for table raw_product_catalog columns/order.no'
    );

    expect(nestedColumnMessage).toEqual(
      'Request Description for table raw_product_catalog columns/address.city'
    );
    expect(dottedChildMessage).toEqual(
      'Request Description for table raw_product_catalog columns/address.zip.code'
    );
  });

  it('function getTaskMessage should use the display name of a dotted top-level column only', () => {
    const entityData = {
      ...mockTableData,
      columns: [
        {
          name: 'order.no',
          displayName: 'Order Number',
          dataType: DataType.Varchar,
        },
        {
          name: 'address.city',
          displayName: 'Flat City',
          dataType: DataType.Varchar,
        },
      ],
    } as Table;

    const dottedColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      entityData,
      value: '""order.no""',
      field: 'columns',
    });
    const nestedColumnMessage = getTaskMessage({
      ...taskDescriptionMessage,
      entityData,
      value: '"address.city"',
      field: 'columns',
    });

    expect(dottedColumnMessage).toEqual(
      'Request Description for table raw_product_catalog columns/Order Number'
    );
    expect(nestedColumnMessage).toEqual(
      'Request Description for table raw_product_catalog columns/address.city'
    );
  });
});

describe('Tests for fetchOptions', () => {
  it('function fetchOptions should trigger setOptions without filtered options', async () => {
    const mockSetOptions = jest.fn();

    (getUserAndTeamSearch as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(MOCK_ASSIGNEE_DATA)
    );

    await act(async () => {
      fetchOptions({ query: 'test_user', setOptions: mockSetOptions });
    });

    expect(mockSetOptions).toHaveBeenCalledWith([
      {
        label: 'Ashish Gupta',
        displayName: 'Ashish Gupta',
        name: 'ashish',
        type: 'user',
        value: '18ca6cd1-d696-4a22-813f-c7a42fc09dc4',
      },
      {
        displayName: 'Ashley King',
        label: 'Ashley King',
        name: 'ashley_king5',
        type: 'user',
        value: '0c83a592-7ced-4156-b235-01726259a0e7',
      },
    ]);
  });

  it('function fetchOptions should trigger setOptions with filtered options', async () => {
    const mockSetOptions = jest.fn();

    (getUserAndTeamSearch as jest.Mock).mockImplementationOnce(() =>
      Promise.resolve(MOCK_ASSIGNEE_DATA)
    );

    await act(async () => {
      fetchOptions({
        query: 'test_user',
        setOptions: mockSetOptions,
        currentUserId: '18ca6cd1-d696-4a22-813f-c7a42fc09dc4',
      });
    });

    expect(mockSetOptions).toHaveBeenCalledWith([
      {
        displayName: 'Ashley King',
        label: 'Ashley King',
        name: 'ashley_king5',
        type: 'user',
        value: '0c83a592-7ced-4156-b235-01726259a0e7',
      },
    ]);
  });
});

describe('Tests for getTaskAssignee', () => {
  it('should return empty data is no owner and reviewer', async () => {
    const response = getTaskAssignee({} as Glossary);

    expect(response).toEqual([]);
  });

  it('should return owner data if no reviewer present', async () => {
    const response = getTaskAssignee({
      owners: [
        {
          deleted: false,
          displayName: 'David',
          fullyQualifiedName: 'david',
          href: 'http://localhost:8585/api/v1/users/5e08061e-4cf2-46d0-93e3-2f0cc38844db',
          id: '5e08061e-4cf2-46d0-93e3-2f0cc38844db',
          name: 'david',
          type: 'user',
        },
      ],
    } as Glossary);

    expect(response).toEqual([
      {
        label: 'David',
        name: 'david',
        type: 'user',
        value: '5e08061e-4cf2-46d0-93e3-2f0cc38844db',
      },
    ]);
  });

  it('should return reviewer data if present', async () => {
    const response = getTaskAssignee({
      reviewers: [
        {
          deleted: false,
          displayName: 'Rolex',
          fullyQualifiedName: 'rolex',
          href: 'http://localhost:8585/api/v1/users/aa1eee18-5468-40f8-9ddc-e73f6fb9917f',
          id: 'aa1eee18-5468-40f8-9ddc-e73f6fb9917f',
          name: 'rolex',
          type: 'user',
        },
      ],
      owners: [
        {
          deleted: false,
          displayName: 'David',
          fullyQualifiedName: 'david',
          href: 'http://localhost:8585/api/v1/users/5e08061e-4cf2-46d0-93e3-2f0cc38844db',
          id: '5e08061e-4cf2-46d0-93e3-2f0cc38844db',
          name: 'david',
          type: 'user',
        },
      ],
    } as Glossary);

    expect(response).toEqual([
      {
        label: 'Rolex',
        name: 'rolex',
        type: 'user',
        value: 'aa1eee18-5468-40f8-9ddc-e73f6fb9917f',
      },
    ]);
  });
});

describe('Tests for getNormalizedTaskPayload', () => {
  it('should normalize description payload fields', () => {
    const payload = getNormalizedTaskPayload({
      id: 'description-task',
      createdBy: { id: 'creator-id', type: 'user' },
      taskId: 'TASK-00010',
      name: 'Update description',
      category: TaskCategory.MetadataUpdate,
      type: TaskEntityType.DescriptionUpdate,
      status: TaskEntityStatus.Open,
      priority: TaskPriority.Medium,
      payload: {
        fieldPath: 'description',
        currentDescription: 'Current description',
        newDescription: 'Updated description',
      },
    });

    expect(payload).toEqual(
      expect.objectContaining({
        fieldPath: 'description',
        currentDescription: 'Current description',
        newDescription: 'Updated description',
        suggestedValue: 'Updated description',
        isSuggestionEmpty: false,
      })
    );
  });

  it('should normalize tag update payload fields and legacy suggested value', () => {
    const payload = getNormalizedTaskPayload({
      id: 'tag-task',
      createdBy: { id: 'creator-id', type: 'user' },
      taskId: 'TASK-00011',
      name: 'Update tags',
      category: TaskCategory.MetadataUpdate,
      type: TaskEntityType.TagUpdate,
      status: TaskEntityStatus.Open,
      priority: TaskPriority.Medium,
      payload: {
        fieldPath: 'columns.email.tags',
        currentTags: [
          {
            tagFQN: 'PII.Sensitive',
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        ],
        tagsToAdd: [
          {
            tagFQN: 'PersonalData.Personal',
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        ],
        tagsToRemove: [
          {
            tagFQN: 'PII.Sensitive',
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        ],
      },
    });

    expect(payload.currentTags).toHaveLength(1);
    expect(payload.suggestedTags).toEqual([
      expect.objectContaining({
        tagFQN: 'PersonalData.Personal',
      }),
    ]);
    expect(payload.suggestedValue).toContain('PersonalData.Personal');
    expect(payload.isSuggestionEmpty).toBe(false);
  });
});

describe('Tests for task approval status helpers', () => {
  it('should treat only terminal task states as terminal', () => {
    expect(isTaskTerminalStatus(TaskEntityStatus.Approved)).toBe(true);
    expect(isTaskTerminalStatus(TaskEntityStatus.Completed)).toBe(true);
    expect(isTaskTerminalStatus(TaskEntityStatus.Open)).toBe(false);
  });

  it('should mark open task responses as pending further approval', () => {
    expect(
      isTaskPendingFurtherApproval({
        id: 'pending-task',
        createdBy: { id: 'creator-id', type: 'user' },
        taskId: 'TASK-00012',
        name: 'Pending approval',
        category: TaskCategory.Approval,
        type: TaskEntityType.GlossaryApproval,
        status: TaskEntityStatus.Open,
        priority: TaskPriority.Medium,
      })
    ).toBe(true);
    expect(
      isTaskPendingFurtherApproval({
        id: 'approved-task',
        createdBy: { id: 'creator-id', type: 'user' },
        taskId: 'TASK-00013',
        name: 'Approved task',
        category: TaskCategory.Approval,
        type: TaskEntityType.GlossaryApproval,
        status: TaskEntityStatus.Approved,
        priority: TaskPriority.Medium,
      })
    ).toBe(false);
  });
});

describe('Tests for getTaskDisplayId', () => {
  it('should strip the TASK prefix and leading zeroes to match main UI numbering', () => {
    expect(getTaskDisplayId('TASK-00012')).toBe('12');
    expect(getTaskDisplayId('TASK-00000')).toBe('0');
  });

  it('should fall back to the original identifier when the format is not standard', () => {
    expect(getTaskDisplayId('custom-task-id')).toBe('custom-task-id');
    expect(getTaskDisplayId(undefined)).toBe('');
  });
});

describe('Tests for getTaskEntityFQN', () => {
  it('should return fqn for table entity', async () => {
    const fqn = 'sample_data.ecommerce_db.shopify."dim.product"';
    const response = getTaskEntityFQN(EntityType.TABLE, fqn);

    expect(response).toEqual(fqn);
  });

  it('should return table fqn only when column name present in fqn', async () => {
    const response = getTaskEntityFQN(
      EntityType.TABLE,
      'sample_data.ecommerce_db.shopify."dim.product".address_id'
    );

    expect(response).toEqual('sample_data.ecommerce_db.shopify."dim.product"');
  });

  it('should return fqn as it is if entity type is not table', async () => {
    const fqn = 'sample_looker.customers';
    const response = getTaskEntityFQN(EntityType.DASHBOARD, fqn);

    expect(response).toEqual(fqn);
  });
});

describe('Tests for getEntityTaskTarget', () => {
  it.each([
    [EntityType.TABLE, 'amount', 'columns', 'amount'],
    [EntityType.TABLE, 'profile.child', 'columns', '"profile.child"'],
    [
      EntityType.API_ENDPOINT,
      'requestSchema.default.name',
      'requestSchema.schemaFields',
      '"default.name"',
    ],
    [
      EntityType.API_ENDPOINT,
      'responseSchema.default',
      'responseSchema.schemaFields',
      'default',
    ],
    [
      EntityType.API_ENDPOINT,
      'requestSchema',
      'requestSchema',
      'requestSchema',
    ],
  ])(
    'targets %s field %s as %s / %s',
    (entityType, fieldName, field, value) => {
      expect(getEntityTaskTarget(entityType, fieldName)).toEqual({
        field,
        value,
      });
    }
  );

  it('keeps a dotted api schema field name whole in the task field path', () => {
    const { field, value } = getEntityTaskTarget(
      EntityType.API_ENDPOINT,
      'responseSchema."a.b".c'
    );

    expect(buildTaskFieldPath(field, value, 'description')).toBe(
      'responseSchema.schemaFields."a.b".c.description'
    );
  });
});
