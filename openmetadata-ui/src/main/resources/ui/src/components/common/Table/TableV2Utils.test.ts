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
import type { ColumnType } from './Table.interface';
import {
  getColumnStickyStyle,
  getSelectedKeysSet,
  getStickyBodyCellClass,
  resolveCellValue,
} from './TableV2Utils';

type Row = Record<string, unknown>;

const buildColumn = (partial: Partial<ColumnType<Row>>): ColumnType<Row> =>
  partial as ColumnType<Row>;

describe('resolveCellValue rawValue branch', () => {
  it('walks a nested path when dataIndex is an array', () => {
    const value = resolveCellValue(
      buildColumn({ dataIndex: ['a', 'b'] }),
      { a: { b: 'nested-value' } },
      0
    );

    expect(value).toBe('nested-value');
  });

  it('reads a top-level key when dataIndex is a string', () => {
    expect(
      resolveCellValue(buildColumn({ dataIndex: 'name' }), { name: 'hello' }, 0)
    ).toBe('hello');
    expect(
      resolveCellValue(buildColumn({ dataIndex: 'count' }), { count: 5 }, 0)
    ).toBe('5');
  });

  it('returns null when dataIndex is undefined', () => {
    expect(resolveCellValue(buildColumn({}), {}, 0)).toBeNull();
  });
});

describe('sticky column background', () => {
  it('leaves body cells to the class so dark hover/selected can repaint them', () => {
    expect(getColumnStickyStyle('left', 1)).not.toHaveProperty('background');
    expect(getStickyBodyCellClass('right').split(' ')).toEqual(
      expect.arrayContaining([
        'tw:bg-surface',
        'tw:group-hover:bg-secondary',
        'tw:group-data-[selected]:bg-secondary',
      ])
    );
    expect(getStickyBodyCellClass(undefined)).toBe('');
  });

  it('keeps an explicit header background inline', () => {
    expect(
      getColumnStickyStyle('right', 2, 'var(--om-color-bg-secondary)')
    ).toMatchObject({ background: 'var(--om-color-bg-secondary)' });
  });
});

describe('getSelectedKeysSet', () => {
  it('stays controlled with an empty set while the passed selectedRowKeys is still undefined', () => {
    expect(getSelectedKeysSet({ selectedRowKeys: undefined })).toEqual(
      new Set()
    );
  });

  it('stringifies the selected row keys', () => {
    expect(getSelectedKeysSet({ selectedRowKeys: ['a', 1] })).toEqual(
      new Set(['a', '1'])
    );
  });

  it('leaves selection uncontrolled when the caller passes no selectedRowKeys key or no rowSelection', () => {
    expect(getSelectedKeysSet({})).toBeUndefined();
    expect(getSelectedKeysSet(undefined)).toBeUndefined();
  });
});
