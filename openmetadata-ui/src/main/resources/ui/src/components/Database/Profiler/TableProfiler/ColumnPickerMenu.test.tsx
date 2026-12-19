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

import { fireEvent, render, screen } from '@testing-library/react';
import { Column, DataType } from '../../../../generated/entity/data/container';
import ColumnPickerMenu from './ColumnPickerMenu';

const columns: Column[] = [
  {
    name: 'c01',
    dataType: DataType.Int,
    fullyQualifiedName: 'svc.db.schema.tbl.c01',
  },
  {
    name: 'address',
    dataType: DataType.Struct,
    fullyQualifiedName: 'svc.db.schema.tbl.address',
    children: [
      {
        name: 'city',
        dataType: DataType.Varchar,
        fullyQualifiedName: 'svc.db.schema.tbl.address.city',
      },
    ],
  },
];

describe('ColumnPickerMenu', () => {
  it.each([
    ['svc.db.schema.tbl.c01', 'c01'],
    ['svc.db.schema.tbl.address.city', 'city'],
  ])('labels the button with the selected column %s', (fqn, label) => {
    render(
      <ColumnPickerMenu
        activeColumnFqn={fqn}
        columns={columns}
        handleChange={jest.fn()}
      />
    );

    expect(screen.getByTestId('column-picker-menu-button')).toHaveTextContent(
      label
    );
  });

  it('passes the picked column FQN to handleChange', async () => {
    const handleChange = jest.fn();
    render(
      <ColumnPickerMenu
        activeColumnFqn="svc.db.schema.tbl.address.city"
        columns={columns}
        handleChange={handleChange}
      />
    );

    fireEvent.click(screen.getByTestId('column-picker-menu-button'));
    fireEvent.click(
      await screen.findByTestId('column-picker-menu-item-svc.db.schema.tbl.c01')
    );

    expect(handleChange).toHaveBeenCalledWith('svc.db.schema.tbl.c01');
  });
});
