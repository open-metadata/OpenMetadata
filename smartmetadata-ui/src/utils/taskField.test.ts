/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import {
  getColumnObjectByPath,
  getTagTaskFieldPath,
  getTaskAssignee,
  getTaskEntityFQN,
  getTaskMessage,
  TASK_SANITIZE_VALUE_REGEX,
} from './taskField';

const table = {
  name: 'orders',
  displayName: 'Orders',
  fullyQualifiedName: 'svc.db.schema.orders',
  reviewers: [{ id: 'r1', name: 'reviewer.one', displayName: 'Reviewer One', type: 'user' }],
  owners: [{ id: 'o1', name: 'owner.one', displayName: 'Owner One', type: 'user' }],
  columns: [
    {
      name: 'amount',
      displayName: 'Amount',
      tags: [{ tagFQN: 'PII.Sensitive' }],
    },
  ],
};

describe('getTagTaskFieldPath', () => {
  it('returns undefined for entity-level tags', () => {
    expect(getTagTaskFieldPath(undefined, undefined)).toBeUndefined();
    expect(getTagTaskFieldPath('columns', undefined)).toBeUndefined();
  });

  it('quotes a dotted column path the official way', () => {
    expect(getTagTaskFieldPath('columns', 'address.city')).toBe('columns."address.city"');
    expect(getTagTaskFieldPath('messageSchema.schemaFields', 'payload')).toBe(
      'messageSchema.payload',
    );
  });
});

describe('getTaskMessage', () => {
  it('uses the official hardcoded English start message', () => {
    expect(
      getTaskMessage({
        value: null,
        entityType: 'table',
        entityData: table,
        field: null,
        startMessage: 'Request tags',
      }).trim(),
    ).toBe('Request tags for table Orders');
  });

  it('appends the official field/display-name suffix for a column path', () => {
    expect(
      getTaskMessage({
        value: 'amount',
        entityType: 'table',
        entityData: table,
        field: 'columns',
        startMessage: 'Update tags',
      }).trim(),
    ).toBe('Update tags for table Orders columns/Amount');
  });
});

describe('getTaskAssignee', () => {
  it('prefers reviewers, then owners', () => {
    expect(getTaskAssignee(table)).toEqual([
      { label: 'Reviewer One', value: 'r1', type: 'user', name: 'reviewer.one', displayName: 'Reviewer One' },
    ]);
    expect(getTaskAssignee({ ...table, reviewers: [] })).toEqual([
      { label: 'Owner One', value: 'o1', type: 'user', name: 'owner.one', displayName: 'Owner One' },
    ]);
  });
});

describe('getTaskEntityFQN', () => {
  it('truncates a table FQN to service.database.schema.table', () => {
    expect(getTaskEntityFQN('table', 'svc.db.schema.orders.amount')).toBe('svc.db.schema.orders');
    expect(getTaskEntityFQN('topic', 'svc.orders.payload')).toBe('svc.orders.payload');
  });
});

describe('getColumnObjectByPath', () => {
  it('returns the nested column tags for an update-tags payload', () => {
    const column = getColumnObjectByPath(['amount'], table.columns ?? [], 'table');
    expect(column.tags).toEqual([{ tagFQN: 'PII.Sensitive' }]);
  });
});

describe('TASK_SANITIZE_VALUE_REGEX', () => {
  it('strips official wrapping quotes', () => {
    expect('"address.city"'.replaceAll(TASK_SANITIZE_VALUE_REGEX, '')).toBe('address.city');
  });
});
