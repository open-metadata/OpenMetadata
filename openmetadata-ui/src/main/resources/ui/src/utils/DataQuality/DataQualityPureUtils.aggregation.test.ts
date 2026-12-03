/*
 *  Copyright 2024 Collate.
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
import { aggregateTestResultsByEntity } from './DataQualityPureUtils';

describe('aggregateTestResultsByEntity', () => {
  const row = (entityFQN: string, status: string, count: number) => ({
    entityFQN,
    'testCaseResult.testCaseStatus': status,
    document_count: String(count),
  });

  it('should count tests across more than ten entities', () => {
    const rows = Array.from({ length: 20 }, (_, i) =>
      row(`service.db.schema.table.column${i}`, 'success', 1)
    );
    const summary = aggregateTestResultsByEntity(rows);

    expect(summary.total).toEqual({
      failed: 0,
      success: 20,
      aborted: 0,
      total: 20,
    });
    expect(Object.keys(summary)).toHaveLength(21);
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
