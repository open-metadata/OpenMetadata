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
import {
  act,
  fireEvent,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { deleteBusinessProcess } from '../../../../rest/businessProcessAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import {
  CatalogLanguage,
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import BusinessProcessListPage from './BusinessProcessListPage';

const mockNavigate = jest.fn();

jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
}));
jest.mock('../../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../../rest/businessProcessAPI', () => ({
  deleteBusinessProcess: jest.fn(),
}));
const mockPermissions = { businessProcess: { Create: true, ViewAll: true } };
jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({ permissions: mockPermissions }),
}));
jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ currentUser: { id: 'me', name: 'me' } }),
}));
jest.mock('../../../../hooks/paging/useSavedPageSize', () => ({
  useSavedPageSize: () => ({ savedPageSize: 15 }),
}));
jest.mock(
  '../../../../hooks/useEntityPermissions/useBulkEntityPermissions',
  () => ({
    useBulkEntityPermissions: () => ({
      flagsByFqn: {
        orders: { canDelete: true },
        onboarding: { canDelete: false },
      },
    }),
  })
);
jest.mock('../../../../components/PageLayoutV1/PageLayoutV1', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));
jest.mock(
  '../../../../components/common/atoms/navigation/usePageHeader',
  () => ({
    usePageHeader: ({ actions }: { actions: React.ReactNode }) => ({
      pageHeader: <div>{actions}</div>,
    }),
  })
);
jest.mock('../../../../components/common/NextPrevious/NextPrevious', () => ({
  __esModule: true,
  default: ({
    currentPage,
    paging,
    pagingHandler,
  }: {
    currentPage: number;
    paging: { total: number };
    pagingHandler: (page: { currentPage: number }) => void;
  }) => (
    <button
      data-paged-total={paging.total}
      data-testid="next-page"
      type="button"
      onClick={() => pagingHandler({ currentPage: currentPage + 1 })}>
      {`page ${currentPage}`}
    </button>
  ),
}));
jest.mock(
  '../../../../components/governance/businessProcess/BusinessProcessExchange/BusinessProcessImportDialog',
  () => ({
    __esModule: true,
    default: () => <div data-testid="import-dialog" />,
  })
);

const hit = (source: object) => ({ _source: source });
const response = (rows: object[], total = rows.length) => ({
  hits: { total: { value: total }, hits: rows.map(hit) },
});

const ROWS = [
  {
    id: '1',
    name: 'orders',
    displayName: 'Order to Cash',
    description: 'From order to payment',
    fullyQualifiedName: 'orders',
    published: true,
    publicationStatus: 'Published',
    revision: 3,
    stepCount: 7,
    lastEditedBy: 'amy',
    domains: [{ displayName: 'Sales', name: 'Sales' }],
    owners: [{ displayName: 'Finance', name: 'finance' }],
  },
  {
    id: '2',
    name: 'onboarding',
    displayName: 'Onboarding',
    fullyQualifiedName: 'onboarding',
    published: false,
    stepCount: 4,
  },
  {
    id: '3',
    name: 'refunds',
    displayName: 'Refunds',
    fullyQualifiedName: 'refunds',
    published: true,
    publicationStatus: 'UnpublishedChanges',
    revision: 1,
  },
];

const searchBox = () =>
  within(screen.getByTestId('business-process-search')).getByRole('textbox');

const renderPage = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <BusinessProcessListPage />
    </MemoryRouter>
  );

beforeEach(() => {
  jest.clearAllMocks();
  mockPermissions.businessProcess.Create = true;
  (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
    pageSize === 1 ? response([], 3) : response(ROWS, 3)
  );
});

describe('BusinessProcessListPage count', () => {
  afterEach(restoreKeyTranslation);

  const readCount = async (
    language: CatalogLanguage,
    matching: number,
    library: number
  ) => {
    await mockCatalogTranslation(language);
    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
      pageSize === 1 ? response([], library) : response(ROWS, matching)
    );
    renderPage();
    await screen.findByTestId(`business-process-row-${ROWS[0].name}`);

    return screen.getByTestId('business-process-count').textContent;
  };

  it.each([
    [1, 1, '1 of 1 business process'],
    [3, 21, '3 of 21 business processes'],
    [12345, 12345, '12345 of 12345 business processes'],
  ])('reads case %# in English', async (matching, library, expected) => {
    expect(await readCount('en-US', matching, library)).toBe(expected);
  });

  it.each([
    [1, 1, '1 из 1 бизнес-процесса'],
    [3, 3, '3 из 3 бизнес-процессов'],
    [3, 5, '3 из 5 бизнес-процессов'],
  ])('reads case %# in Russian', async (matching, library, expected) => {
    expect(await readCount('ru-RU', matching, library)).toBe(expected);
  });
});

describe('BusinessProcessListPage', () => {
  it('lists each process with its status and the count of what is shown', async () => {
    renderPage();

    const row = await screen.findByTestId('business-process-row-orders');

    expect(row).toHaveTextContent('Order to Cash');
    expect(row).toHaveTextContent('From order to payment');
    expect(row).toHaveTextContent('Sales');
    expect(row).toHaveTextContent('Finance');
    expect(row).toHaveTextContent('label.published-version');
    expect(
      screen.getByTestId('business-process-row-onboarding')
    ).toHaveTextContent('label.draft');
    expect(
      screen.getByTestId('business-process-row-refunds')
    ).toHaveTextContent('label.unpublished-changes');
    expect(screen.getByTestId('business-process-count')).toHaveTextContent(
      'message.business-process-count'
    );
  });

  it('asks the search API for the tab and the typed text, newest first', async () => {
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    await act(async () => {
      fireEvent.click(screen.getByTestId('business-process-tab-drafts'));
    });

    await waitFor(() =>
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({
          searchIndex: 'businessProcess',
          sortField: 'lastEditedAt',
          sortOrder: 'desc',
          pageNumber: 1,
          queryFilter: {
            query: { bool: { filter: [{ term: { published: false } }] } },
          },
        })
      )
    );
  });

  describe('whole-library counts', () => {
    afterEach(restoreKeyTranslation);

    it('counts the whole library per tab and in the footer while a search narrows the rows', async () => {
      await mockCatalogTranslation('en-US');
      (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
        pageSize === 1 ? response([], 9) : response(ROWS, 3)
      );
      renderPage();
      await screen.findByTestId('business-process-row-orders');
      (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
        pageSize === 1 ? response([], 9) : response(ROWS.slice(0, 1), 1)
      );

      fireEvent.change(searchBox(), { target: { value: 'order' } });
      await waitFor(() =>
        expect(screen.queryByTestId('business-process-row-refunds')).toBeNull()
      );

      const countCalls = (searchQuery as jest.Mock).mock.calls.filter(
        ([params]) => params.pageSize === 1
      );

      expect(
        countCalls.some(([params]) => JSON.stringify(params).includes('order'))
      ).toBe(false);
      expect(screen.getByTestId('business-process-tab-all')).toHaveTextContent(
        '9'
      );
      expect(screen.getByTestId('business-process-count')).toHaveTextContent(
        /^1 of 9 business process(es)?$/
      );
    });
  });

  it('names the tab list apart from the table and the actions column', async () => {
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    expect(screen.getByRole('tablist')).toHaveAccessibleName(
      'label.filter-plural'
    );
    expect(screen.getByRole('table')).toHaveAccessibleName(
      'label.business-process-plural'
    );
    expect(
      screen.getByRole('columnheader', { name: 'label.actions' })
    ).toBeInTheDocument();
  });

  it('opens the designer when a row is clicked', async () => {
    renderPage();

    fireEvent.click(await screen.findByTestId('business-process-row-orders'));

    await waitFor(() =>
      expect(mockNavigate).toHaveBeenCalledWith('/businessProcess/orders')
    );
  });

  it('opens the designer when Enter is pressed on a focused row', async () => {
    renderPage();

    fireEvent.keyDown(
      await screen.findByTestId('business-process-row-orders'),
      {
        key: 'Enter',
      }
    );

    await waitFor(() =>
      expect(mockNavigate).toHaveBeenCalledWith('/businessProcess/orders')
    );
  });

  it('opens the designer when Space is pressed on a focused row', async () => {
    renderPage();

    fireEvent.keyDown(
      await screen.findByTestId('business-process-row-orders'),
      { key: ' ' }
    );

    await waitFor(() =>
      expect(mockNavigate).toHaveBeenCalledWith('/businessProcess/orders')
    );
  });

  it('does not open the row when its actions menu is opened or an action is chosen', async () => {
    (deleteBusinessProcess as jest.Mock).mockResolvedValue(undefined);
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    fireEvent.click(screen.getByTestId('business-process-actions-orders'));

    expect(
      await screen.findByTestId('business-process-action-export')
    ).toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('business-process-action-delete'));
    await screen.findByTestId('business-process-delete-dialog');

    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('offers Delete only on rows the user may delete, and asks before deleting', async () => {
    (deleteBusinessProcess as jest.Mock).mockResolvedValue(undefined);
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    fireEvent.click(screen.getByTestId('business-process-actions-onboarding'));

    expect(screen.queryByTestId('business-process-action-delete')).toBeNull();

    fireEvent.keyDown(document.activeElement ?? document.body, {
      key: 'Escape',
    });

    fireEvent.click(screen.getByTestId('business-process-actions-orders'));
    fireEvent.click(
      await screen.findByTestId('business-process-action-delete')
    );

    const dialog = await screen.findByTestId('business-process-delete-dialog');

    expect(deleteBusinessProcess).not.toHaveBeenCalled();

    fireEvent.click(
      within(dialog).getByTestId('business-process-delete-confirm')
    );

    await waitFor(() =>
      expect(deleteBusinessProcess).toHaveBeenCalledWith('1')
    );
  });

  it('shows the first-run state with both entry points when nothing exists', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(response([], 0));
    renderPage();

    expect(
      await screen.findByTestId('business-process-empty')
    ).toBeInTheDocument();
  });

  it('offers to clear the search and tab when nothing matches, and the rows come back', async () => {
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    (searchQuery as jest.Mock).mockImplementation(async (params) =>
      params.pageSize === 1 ||
      JSON.stringify(params.queryFilter).includes('"published"') ||
      JSON.stringify(params.queryFilter).includes('zzz')
        ? response([], 0)
        : response(ROWS, 3)
    );
    await act(async () => {
      fireEvent.click(screen.getByTestId('business-process-tab-drafts'));
    });
    fireEvent.change(searchBox(), {
      target: { value: 'zzz' },
    });
    await waitFor(() =>
      expect(JSON.stringify((searchQuery as jest.Mock).mock.calls)).toContain(
        'zzz'
      )
    );

    const empty = await screen.findByTestId('business-process-no-results');

    expect(screen.queryByTestId('business-process-empty')).toBeNull();

    await act(async () => {
      fireEvent.click(within(empty).getByRole('button'));
    });

    expect(
      await screen.findByTestId('business-process-row-orders')
    ).toBeInTheDocument();

    await waitFor(() => expect(searchBox()).toHaveValue(''));

    expect(screen.getByTestId('business-process-tab-all')).toHaveAttribute(
      'aria-selected',
      'true'
    );
    expect(screen.queryByTestId('business-process-no-results')).toBeNull();
  });

  it('tells a viewer who may not create that nothing exists yet, with no create actions', async () => {
    mockPermissions.businessProcess.Create = false;
    (searchQuery as jest.Mock).mockResolvedValue(response([], 0));
    renderPage();

    const empty = await screen.findByTestId('business-process-empty');

    expect(
      within(empty).getByText('message.business-process-empty-title')
    ).toBeInTheDocument();
    expect(within(empty).queryByRole('button')).toBeNull();
    expect(screen.queryByTestId('permission-error-placeholder')).toBeNull();
  });

  it('opens the import dialog from the first-run state', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(response([], 0));
    renderPage();

    const empty = await screen.findByTestId('business-process-empty');
    fireEvent.click(
      within(empty).getByRole('button', { name: 'label.import-bpmn' })
    );

    expect(await screen.findByTestId('import-dialog')).toBeInTheDocument();
    expect(
      within(empty).getByRole('button', { name: 'label.new-business-process' })
    ).toBeInTheDocument();
  });

  it('steps back to the last page that has rows when its page is past the end, rather than calling the list empty', async () => {
    let remaining = 31;
    (searchQuery as jest.Mock).mockImplementation(
      async ({ pageNumber, pageSize }) => {
        const start = (pageNumber - 1) * pageSize;
        const shown =
          pageSize === 1
            ? []
            : ROWS.slice(0, Math.max(0, Math.min(3, remaining - start)));

        return response(shown, remaining);
      }
    );
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    await act(async () => {
      fireEvent.click(screen.getByTestId('next-page'));
    });
    await screen.findByText('page 2');
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-page'));
    });
    await screen.findByText('page 3');
    remaining = 30;
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-page'));
    });

    expect(await screen.findByText('page 2')).toBeInTheDocument();
    expect(
      await screen.findByTestId('business-process-row-orders')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('business-process-empty')).toBeNull();
    expect(screen.queryByTestId('business-process-no-results')).toBeNull();
  });

  it('shows only the count, with no pager, when every row fits on one page', async () => {
    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
      pageSize === 1 ? response([], 3) : response(ROWS, 3)
    );
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    expect(screen.getByTestId('business-process-count')).toBeInTheDocument();
    expect(screen.queryByTestId('next-page')).toBeNull();
  });

  it('pages only through the 10,000 rows search can serve', async () => {
    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
      pageSize === 1 ? response([], 12345) : response(ROWS, 12345)
    );
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    expect(screen.getByTestId('next-page')).toHaveAttribute(
      'data-paged-total',
      '9990'
    );
  });

  it('shows the error, not page 1, when a later page cannot be read, and Reload retries that page', async () => {
    let isDown = false;
    (searchQuery as jest.Mock).mockImplementation(
      async ({ pageNumber, pageSize }) => {
        if (isDown && pageNumber === 2) {
          throw new Error('search is down');
        }

        return pageSize === 1 ? response([], 16) : response(ROWS, 16);
      }
    );
    renderPage();
    await screen.findByTestId('business-process-row-orders');

    isDown = true;
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-page'));
    });

    const error = await screen.findByTestId('business-process-error');

    expect(screen.queryByText('page 1')).toBeNull();
    expect(screen.queryByTestId('business-process-row-orders')).toBeNull();

    isDown = false;
    await act(async () => {
      fireEvent.click(within(error).getByRole('button'));
    });

    expect(await screen.findByText('page 2')).toBeInTheDocument();
    expect(
      await screen.findByTestId('business-process-row-orders')
    ).toBeInTheDocument();
  });

  it('says something went wrong, not that nothing exists, when the rows cannot be read', async () => {
    (searchQuery as jest.Mock).mockRejectedValue(new Error('search is down'));
    renderPage();

    const error = await screen.findByTestId('business-process-error');

    expect(
      within(error).getByText('message.something-went-wrong')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('business-process-empty')).toBeNull();
    expect(screen.queryByTestId('business-process-no-results')).toBeNull();

    (searchQuery as jest.Mock).mockImplementation(async ({ pageSize }) =>
      pageSize === 1 ? response([], 3) : response(ROWS, 3)
    );
    await act(async () => {
      fireEvent.click(within(error).getByRole('button'));
    });

    expect(
      await screen.findByTestId('business-process-row-orders')
    ).toBeInTheDocument();
  });
});
