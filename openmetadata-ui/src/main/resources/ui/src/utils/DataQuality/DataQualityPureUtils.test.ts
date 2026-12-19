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
import type { Operation } from 'fast-json-patch';
import type { TestCaseFormType } from '../../components/DataQuality/AddDataQualityTest/AddDataQualityTest.interface';
import type { TestCase } from '../../generated/tests/testCase';
import {
  aggregateTestResultsByEntity,
  createUpdatedTestCasePatch,
  getNotCoveredTablesQueryFilter,
} from './DataQualityPureUtils';

const baseTestCase = {
  name: 'tc',
  description: 'old',
  displayName: 'Old Display',
} as TestCase;

const buildValue = (description: string | undefined): TestCaseFormType =>
  ({
    description,
    displayName: 'Old Display',
  } as TestCaseFormType);

const findDescriptionOp = (ops: Operation[]): Operation | undefined =>
  ops.find((op) => op.path === '/description');

describe('createUpdatedTestCasePatch description branch', () => {
  it('keeps the existing description untouched when showOnlyParameter is true', () => {
    const ops = createUpdatedTestCasePatch({
      testCase: baseTestCase,
      value: buildValue('new'),
      createTestCaseObject: {},
      showOnlyParameter: true,
      isComputeRowCountFieldVisible: false,
    });

    expect(findDescriptionOp(ops)).toBeUndefined();
  });

  it('applies the form description when it is not empty', () => {
    const ops = createUpdatedTestCasePatch({
      testCase: baseTestCase,
      value: buildValue('new'),
      createTestCaseObject: {},
      showOnlyParameter: false,
      isComputeRowCountFieldVisible: false,
    });

    expect(findDescriptionOp(ops)).toEqual({
      op: 'replace',
      path: '/description',
      value: 'new',
    });
  });

  it('removes the description when the form value is empty', () => {
    const ops = createUpdatedTestCasePatch({
      testCase: baseTestCase,
      value: buildValue(''),
      createTestCaseObject: {},
      showOnlyParameter: false,
      isComputeRowCountFieldVisible: false,
    });

    expect(findDescriptionOp(ops)?.op).toBe('remove');
  });
});

describe('getNotCoveredTablesQueryFilter', () => {
  it('scopes a domain to its sub-domains, matching the coverage count', () => {
    const { must } = getNotCoveredTablesQueryFilter({
      domainFqn: 'Parent',
    }).query.bool;

    expect(must).toContainEqual({
      bool: {
        should: [
          { term: { 'domains.fullyQualifiedName': 'Parent' } },
          { prefix: { 'domains.fullyQualifiedName': 'Parent.' } },
        ],
      },
    });
  });
});

describe('aggregateTestResultsByEntity', () => {
  const row = (entityFQN: string, status: string, count: number) => ({
    entityFQN,
    'testCaseResult.testCaseStatus': status,
    document_count: String(count),
  });

  it('should include tests without results in both totals but not status counts', () => {
    const table = 'service.db.schema.table';
    const column = `${table}.column`;
    const summary = aggregateTestResultsByEntity([
      row(table, 'success', 2),
      row(table, 'notrun', 3),
      row(column, 'failed', 2),
      row(column, 'aborted', 1),
      row(column, 'notrun', 1),
    ]);

    expect(summary[table]).toEqual({
      failed: 0,
      success: 2,
      aborted: 0,
      total: 5,
    });
    expect(summary[column]).toEqual({
      failed: 2,
      success: 0,
      aborted: 1,
      total: 4,
    });
    expect(summary.total).toEqual({
      failed: 2,
      success: 2,
      aborted: 1,
      total: 9,
    });
  });

  it('should include tests when none have execution results', () => {
    const summary = aggregateTestResultsByEntity([
      row('service.db.schema.table', 'notrun', 3),
    ]);

    expect(summary.total).toEqual({
      failed: 0,
      success: 0,
      aborted: 0,
      total: 3,
    });
  });

  it('should return zero counts for an empty result', () => {
    expect(aggregateTestResultsByEntity([])).toEqual({
      total: { failed: 0, success: 0, aborted: 0, total: 0 },
    });
  });
});
