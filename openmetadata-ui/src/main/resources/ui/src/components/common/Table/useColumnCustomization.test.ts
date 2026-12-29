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
import { act, renderHook } from '@testing-library/react';
import { User } from '../../../generated/entity/teams/user';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useColumnCustomization } from './useColumnCustomization';

const COLUMNS = ['name', 'owners', 'tags'].map((key) => ({ key, title: key }));
const STATIC = ['name'];
const DEFAULT = ['owners'];
const ALL_VISIBLE = ['owners', 'tags', 'region'];

const renderWithSaved = (saved: string[]) => {
  usePersistentStorage.setState({ preferences: {} });
  usePersistentStorage.getState().setUserPreference('alice', {
    selectedEntityTableColumns: { list: saved },
  });

  return renderHook(() =>
    useColumnCustomization({
      columns: COLUMNS,
      staticVisibleColumns: STATIC,
      defaultVisibleColumns: DEFAULT,
      entityKey: 'list',
    })
  ).result;
};

describe('useColumnCustomization with a saved column that no longer exists', () => {
  beforeEach(() =>
    useApplicationStore.setState({ currentUser: { name: 'alice' } as User })
  );

  it('leaves it out of the menu, so the bulk action shows the hidden column', () => {
    const result = renderWithSaved(['owners', 'columnCustomProperty.gone']);

    expect(
      result.current.customizeDropdownProps.columnDropdownSelections
    ).toEqual(['owners']);

    act(() => result.current.customizeDropdownProps.onBulkAction());

    expect(result.current.visibleColumns.map(({ key }) => key)).toEqual([
      'name',
      'owners',
      'tags',
    ]);
  });

  it('keeps it when every column is shown, and drops it when all are hidden', () => {
    const result = renderWithSaved(['columnCustomProperty.loading']);
    const saved = () =>
      usePersistentStorage.getState().preferences.alice
        .selectedEntityTableColumns;

    act(() => result.current.customizeDropdownProps.onBulkAction());

    expect(saved()).toEqual({
      list: ['columnCustomProperty.loading', 'owners', 'tags'],
    });

    act(() => result.current.customizeDropdownProps.onBulkAction());

    expect(saved()).toEqual({ list: [] });
  });

  it('keeps it in the saved choice when another column is toggled', () => {
    const result = renderWithSaved(['columnCustomProperty.loading']);

    act(() => result.current.customizeDropdownProps.onSelect('tags', true));

    expect(
      usePersistentStorage.getState().preferences.alice
        .selectedEntityTableColumns
    ).toEqual({ list: ['columnCustomProperty.loading', 'tags'] });
  });
});

describe('useColumnCustomization with a column that arrives after a reorder', () => {
  it('keeps the chosen order in the menu and the table, with the new column last', () => {
    usePersistentStorage.setState({ preferences: {} });
    const { result, rerender } = renderHook(
      ({ columns }) =>
        useColumnCustomization({
          columns,
          staticVisibleColumns: STATIC,
          defaultVisibleColumns: ALL_VISIBLE,
          entityKey: 'list',
        }),
      { initialProps: { columns: COLUMNS } }
    );
    const menu = () =>
      result.current.customizeDropdownProps.dropdownColumnList.map(
        ({ value }) => value
      );

    act(() =>
      result.current.customizeDropdownProps.onMoveItem([
        { label: 'tags', value: 'tags' },
        { label: 'owners', value: 'owners' },
      ])
    );
    const region = { key: 'region', title: 'region' };
    rerender({ columns: [COLUMNS[0], region, ...COLUMNS.slice(1)] });

    expect(menu()).toEqual(['tags', 'owners', 'region']);
    expect(result.current.visibleColumns.map(({ key }) => key)).toEqual([
      'name',
      'tags',
      'owners',
      'region',
    ]);
  });
});

describe('useColumnCustomization on the first render', () => {
  it('already shows the saved columns, not only the static one', () => {
    useApplicationStore.setState({ currentUser: { name: 'alice' } as User });
    usePersistentStorage.setState({ preferences: {} });
    usePersistentStorage.getState().setUserPreference('alice', {
      selectedEntityTableColumns: { list: ['tags'] },
    });
    const renders: unknown[] = [];

    renderHook(() => {
      const { visibleColumns } = useColumnCustomization({
        columns: COLUMNS,
        staticVisibleColumns: STATIC,
        defaultVisibleColumns: DEFAULT,
        entityKey: 'list',
      });
      renders.push(visibleColumns.map(({ key }) => key));
    });

    expect(renders[0]).toEqual(['name', 'tags']);
  });
});
