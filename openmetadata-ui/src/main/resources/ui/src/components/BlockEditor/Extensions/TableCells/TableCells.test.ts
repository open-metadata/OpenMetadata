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

import { readColumnWidths } from './TableCells';

const readCells = (columns: string, cells: string) => {
  const host = document.createElement('div');
  host.innerHTML = `<table><colgroup>${columns}</colgroup><tbody><tr>${cells}</tr></tbody></table>`;

  return [...host.querySelectorAll('td')].map(readColumnWidths);
};

describe('readColumnWidths', () => {
  it.each([
    [
      'the style of the columns, as an article is saved',
      '<col style="width: 478px;"><col style="width: 159px;">',
      '<td></td><td></td>',
      [[478], [159]],
    ],
    [
      'the width attribute of the columns',
      '<col width="120"><col>',
      '<td></td><td></td>',
      [[120], null],
    ],
    [
      'every column of a cell that covers more',
      '<col style="width: 100px;"><col style="width: 200px;"><col style="width: 300px;">',
      '<td colspan="2"></td><td></td>',
      [[100, 200], [300]],
    ],
    [
      'the cell itself, as it is copied',
      '',
      '<td colwidth="90,80" colspan="2"></td>',
      [[90, 80]],
    ],
    [
      'no width from columns that only have a least one, or a share',
      '<col style="min-width: 25px;"><col style="width: 50%;">',
      '<td></td><td></td>',
      [null, null],
    ],
  ])('reads %s', (_name, columns, cells, expected) => {
    expect(readCells(columns, cells)).toEqual(expected);
  });

  it('counts the column of a cell that spans rows in the rows below it', () => {
    const cells =
      '<td rowspan="2" colspan="2"></td><td></td></tr><tr><td></td></tr><tr><td></td><td></td><td></td>';
    const columns =
      '<col style="width: 200px;"><col style="width: 80px;"><col style="width: 60px;">';

    expect(readCells(columns, cells)).toEqual([
      [200, 80],
      [60],
      [60],
      [200],
      [80],
      [60],
    ]);
  });
});
