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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { CursorType } from '../../../../enums/pagination.enum';
import { getDataModels } from '../../../../rest/dashboardAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { NextPreviousProps } from '../../../common/NextPrevious/NextPrevious.interface';
import DataModelTable from './DataModelsTable';

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn((selector) =>
    selector({ currentUser: { name: 'paging-user' } })
  ),
}));

jest.mock('../../../common/NextPrevious/NextPrevious', () =>
  jest
    .fn()
    .mockImplementation(({ currentPage, pagingHandler }: NextPreviousProps) => (
      <button
        data-testid="next-page"
        onClick={() =>
          pagingHandler({
            cursorType: CursorType.AFTER,
            currentPage: currentPage + 1,
          })
        }>
        {`page-${currentPage}`}
      </button>
    ))
);

jest.mock('../../../common/RichTextEditor/RichTextEditorPreviewerV1', () =>
  jest.fn().mockImplementation(() => <p>testRichTextEditorPreviewer</p>)
);

jest.mock('../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../../../rest/dashboardAPI', () => ({
  getDataModels: jest.fn().mockResolvedValue({
    data: [],
    paging: { after: 'page-2-cursor', total: 30 },
  }),
}));

describe('DataModelTable with a real router', () => {
  it('stays on the next page after paging forward', async () => {
    await act(async () => {
      render(
        <MemoryRouter>
          <DataModelTable handleShowDeleted={jest.fn()} showDeleted={false} />
        </MemoryRouter>
      );
    });

    await act(async () => {
      fireEvent.click(await screen.findByTestId('next-page'));
    });

    expect(screen.getByTestId('next-page')).toHaveTextContent('page-2');
    expect(getDataModels).toHaveBeenLastCalledWith(
      expect.objectContaining({ after: 'page-2-cursor' })
    );
  });

  it('pages a Name-sorted list from REST with the sort-aware cursor', async () => {
    // A page change merges its URL update into the browser URL, so the sort must live there too.
    window.history.pushState({}, '', '/service?dataModelSort=asc');

    await act(async () => {
      render(
        <MemoryRouter initialEntries={['/service?dataModelSort=asc']}>
          <DataModelTable handleShowDeleted={jest.fn()} showDeleted={false} />
        </MemoryRouter>
      );
    });

    expect(getDataModels).toHaveBeenLastCalledWith(
      expect.objectContaining({ sortBy: 'displayName', sortOrder: 'asc' })
    );

    await act(async () => {
      fireEvent.click(await screen.findByTestId('next-page'));
    });

    expect(getDataModels).toHaveBeenLastCalledWith(
      expect.objectContaining({
        after: 'page-2-cursor',
        sortBy: 'displayName',
        sortOrder: 'asc',
      })
    );
    expect(searchQuery).not.toHaveBeenCalled();

    window.history.pushState({}, '', '/');
  });
});
