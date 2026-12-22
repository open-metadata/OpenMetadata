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
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import { EntityFields } from '../../../enums/AdvancedSearch.enum';
import {
  deleteDriveFile,
  getContextFileById,
  listContextFiles,
  listFolders,
} from '../../../rest/assetAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import ContextCenterDocumentsPage from './ContextCenterDocumentsPage';

// Resource-level permission (getResourcePermission(KNOWLEDGE_PAGE)) — no prior
// test coverage. This suite covers the flagged raw `permissions.EditAll` read
// (now `canEditAll`), wired to DocumentsView's `canEdit` prop.

const mockGetResourcePermission = jest.fn();

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    getResourcePermission: mockGetResourcePermission,
  }),
}));

jest.mock('../../../rest/assetAPI', () => ({
  listContextFiles: jest.fn().mockResolvedValue({
    data: [{ id: 'file-1', name: 'file-1.pdf' }],
    paging: { total: 1 },
  }),
  listFolders: jest.fn().mockResolvedValue({ data: [], paging: { total: 0 } }),
  // Opening a preview reads the document over REST, so the default resolves like the real call.
  getContextFileById: jest.fn((id: string) =>
    Promise.resolve({ id, name: `${id}.pdf` })
  ),
  deleteDriveFile: jest.fn(),
  downloadDriveFiles: jest.fn(),
  bulkDeleteDriveFiles: jest.fn(),
  bulkMoveFilesToFolder: jest.fn(),
}));

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockResolvedValue({ hits: { hits: [] } }),
}));

jest.mock('../../../utils/ContextCenterClassBase', () => ({
  __esModule: true,
  default: { getPageContainerClassName: jest.fn().mockReturnValue('') },
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../components/common/DocumentTitle/DocumentTitle', () => ({
  __esModule: true,
  default: () => null,
}));

jest.mock(
  '../../../components/ContextCenter/ContextCenterHeader/ContextCenterHeader.component',
  () => ({
    __esModule: true,
    default: jest.fn().mockImplementation(({ onSearch }) => (
      <div data-testid="context-center-header">
        {onSearch && (
          <button
            data-testid="trigger-search-btn"
            onClick={() => onSearch('query')}>
            search
          </button>
        )}
      </div>
    )),
  })
);

jest.mock(
  '../../../components/ContextCenter/DocumentsView/DocumentFolderView.component',
  () => ({
    __esModule: true,
    default: jest.fn().mockImplementation(({ onSelectFolder }) => (
      <div data-testid="document-folder-view">
        {onSelectFolder && (
          <button
            data-testid="select-folder-btn"
            onClick={() => onSelectFolder('folder-1')}>
            folder
          </button>
        )}
      </div>
    )),
  })
);

jest.mock(
  '../../../components/ContextCenter/DocumentsView/DocumentsView.component',
  () => ({
    __esModule: true,
    default: jest
      .fn()
      .mockImplementation(
        ({
          canEdit,
          canDelete,
          data,
          isLoading,
          previewFileId,
          selectedFolderName,
          selectedIds,
          onScrollEnd,
          onSelectFile,
          onClearSelection,
          onDeleteFile,
          onFileRefreshed,
          onFileUpdated,
          onPreview,
        }) => (
          <div
            data-can-delete={String(Boolean(canDelete))}
            data-can-edit={String(Boolean(canEdit))}
            data-file-count={String(data?.length ?? 0)}
            data-first-file-folder={data?.[0]?.folder?.name ?? ''}
            data-first-file-memory-count={String(data?.[0]?.memoryCount ?? '')}
            data-first-file-never-extracted={String(
              data?.[0]?.neverExtracted ?? ''
            )}
            data-first-file-status={data?.[0]?.processingStatus ?? ''}
            data-first-file-visibility={
              data?.[0]?.shareConfig?.visibility ?? ''
            }
            data-loading={String(Boolean(isLoading))}
            data-preview-file-id={previewFileId ?? ''}
            data-selected-folder-name={selectedFolderName ?? ''}
            data-selected-ids={Array.from(selectedIds ?? []).join(',')}
            data-testid="documents-view">
            <button
              data-testid="scroll-end-btn"
              onClick={() => onScrollEnd?.()}>
              scroll-end
            </button>
            <button
              data-testid="select-file-btn"
              onClick={() => onSelectFile?.('file-1')}>
              select
            </button>
            {/* Opens the first row, which on the search path is a search hit. */}
            <button
              data-testid="preview-first-row-btn"
              onClick={() => onPreview?.(data?.[0])}>
              preview
            </button>
            {/* What a PATCH returns: stored fields only. */}
            <button
              data-testid="update-file-btn"
              onClick={() =>
                onFileUpdated?.({
                  id: 'file-1',
                  name: 'file-1.pdf',
                  processingStatus: 'Processed',
                  shareConfig: { visibility: 'Private', sharedWith: [] },
                })
              }>
              update-file
            </button>
            {/* What an Extract returns: every field the list reads. */}
            <button
              data-testid="refresh-file-btn"
              onClick={() =>
                onFileRefreshed?.({
                  id: 'file-1',
                  name: 'file-1.pdf',
                  folder: { id: 'folder-1', type: 'folder', name: 'finance' },
                  memoryCount: 0,
                  neverExtracted: false,
                  processingStatus: 'ExtractingContext',
                })
              }>
              refresh-file
            </button>
            <button
              data-testid="clear-selection-btn"
              onClick={() => onClearSelection?.()}>
              clear
            </button>
            <button
              data-testid="delete-file-btn"
              onClick={() =>
                onDeleteFile?.({ id: 'file-1', name: 'file-1.pdf' })
              }>
              delete-file
            </button>
          </div>
        )
      ),
  })
);

jest.mock(
  '../../../components/ContextCenter/DocumentsView/DocumentPreviewPanel.component',
  () => ({
    __esModule: true,
    default: ({
      file,
      isDetailLoaded,
      onFileRefreshed,
    }: {
      file: { id: string; processingStatus?: string };
      isDetailLoaded?: boolean;
      onFileRefreshed?: (file: object) => void;
    }) => (
      <div
        data-detail-loaded={String(isDetailLoaded)}
        data-file-status={file.processingStatus ?? ''}
        data-testid="document-preview-panel">
        <button
          data-testid="preview-refresh-file-btn"
          onClick={() =>
            onFileRefreshed?.({
              id: file.id,
              name: `${file.id}.pdf`,
              memoryCount: 0,
              neverExtracted: false,
              processingStatus: 'Failed',
            })
          }>
          refresh-preview
        </button>
      </div>
    ),
  })
);

jest.mock(
  '../../../components/ContextCenter/ArticlesListToolbar/ArticlesListToolbar',
  () => ({
    __esModule: true,
    default: ({
      quickFilters,
      hasActiveFilters,
      onClearFilters,
    }: {
      quickFilters: React.ReactNode;
      hasActiveFilters: boolean;
      onClearFilters: () => void;
    }) => (
      <div data-testid="documents-toolbar">
        {quickFilters}
        {hasActiveFilters && (
          <button data-testid="clear-filters-btn" onClick={onClearFilters}>
            clear-filters
          </button>
        )}
      </div>
    ),
  })
);

const mockPiiTagFilter = {
  key: 'tags.tagFQN',
  label: 'label.tag',
  value: [{ key: 'pii.sensitive', label: 'PII.Sensitive' }],
};

jest.mock('../../../components/Explore/ExploreQuickFilters', () => ({
  __esModule: true,
  default: ({
    defaultQueryFilter,
    index,
    onFieldValueSelect,
  }: {
    defaultQueryFilter?: object;
    index: string;
    onFieldValueSelect: (field: object) => void;
  }) => (
    <div
      data-default-query-filter={JSON.stringify(defaultQueryFilter ?? null)}
      data-index={index}
      data-testid="quick-filters">
      <button
        data-testid="select-tag-filter-btn"
        onClick={() => onFieldValueSelect(mockPiiTagFilter)}>
        tag
      </button>
    </div>
  ),
}));

jest.mock(
  '../../../components/ContextCenter/UploadDocumentModal/UploadDocumentModal.component',
  () => ({
    __esModule: true,
    default: () => null,
  })
);

jest.mock('../../../components/common/DeleteModal/DeleteModal', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(({ open, onDelete, onCancel }) =>
    open ? (
      <div data-testid="delete-modal">
        <button data-testid="confirm-delete-btn" onClick={onDelete}>
          confirm
        </button>
        <button data-testid="cancel-delete-btn" onClick={onCancel}>
          cancel
        </button>
      </div>
    ) : null
  ),
}));

// react-markdown ships ESM and is not in jest's transformIgnorePatterns allowlist, so the
// CreateMemoryModal this page now pulls in transitively fails to parse. Same stub the
// CreateMemoryModal suite uses.
jest.mock('react-markdown', () => ({
  __esModule: true,
  default: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

jest.mock('react-reflex', () => ({
  ReflexContainer: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  ReflexElement: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
  ReflexSplitter: ({ children }: { children: React.ReactNode }) => (
    <div>{children}</div>
  ),
}));

const renderPage = () =>
  render(
    <MemoryRouter>
      <ContextCenterDocumentsPage />
    </MemoryRouter>
  );

describe('ContextCenterDocumentsPage — permissions', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('wires EditAll (via canEditAll) into DocumentsView canEdit when granted', async () => {
    mockGetResourcePermission.mockResolvedValue({
      Create: true,
      Delete: true,
      EditAll: true,
    });

    renderPage();

    await waitFor(() => {
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-can-edit',
        'true'
      );
    });
  });

  it('wires EditAll (via canEditAll) into DocumentsView canEdit when denied', async () => {
    mockGetResourcePermission.mockResolvedValue({
      Create: true,
      Delete: true,
      EditAll: false,
    });

    renderPage();

    await waitFor(() => {
      expect(mockGetResourcePermission).toHaveBeenCalled();
    });

    expect(screen.getByTestId('documents-view')).toHaveAttribute(
      'data-can-edit',
      'false'
    );
  });
});

const NavigateTo = ({ to }: { to: string }) => {
  const navigate = useNavigate();

  return (
    <button data-testid="navigate" onClick={() => navigate(to)}>
      {to}
    </button>
  );
};

const NavigateBack = () => {
  const navigate = useNavigate();

  return (
    <button data-testid="navigate-back" onClick={() => navigate(-1)}>
      Back
    </button>
  );
};

describe('ContextCenterDocumentsPage — previewed document', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetResourcePermission.mockResolvedValue({});
  });

  it('closes the preview when Back returns to the documents list', async () => {
    render(
      <MemoryRouter
        initialEntries={[
          '/context-center/documents',
          '/context-center/documents?document=file-1',
        ]}>
        <ContextCenterDocumentsPage />
        <NavigateBack />
      </MemoryRouter>
    );

    expect(
      await screen.findByTestId('document-preview-panel')
    ).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('navigate-back'));

    await waitFor(() => {
      expect(
        screen.queryByTestId('document-preview-panel')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-preview-file-id',
        ''
      );
    });
  });

  // A list row can be a search hit without relatedEntities; editing from it would replace links it never saw.
  it('reads a previewed list row over REST before its governance becomes editable', async () => {
    let resolveRead: ((file: object) => void) | undefined;
    (getContextFileById as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveRead = resolve;
      })
    );

    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
      </MemoryRouter>
    );

    expect(await screen.findByTestId('document-preview-panel')).toHaveAttribute(
      'data-detail-loaded',
      'false'
    );
    expect(getContextFileById).toHaveBeenCalledWith('file-1');

    await act(async () => {
      resolveRead?.({ id: 'file-1', name: 'file-1.pdf', relatedEntities: [] });
    });

    expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
      'data-detail-loaded',
      'true'
    );
  });

  it('reads the open document again when its row is picked again', async () => {
    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
        'data-detail-loaded',
        'true'
      )
    );

    let resolveRead: ((file: object) => void) | undefined;
    (getContextFileById as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveRead = resolve;
      })
    );
    fireEvent.click(screen.getByTestId('preview-first-row-btn'));

    expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
      'data-detail-loaded',
      'false'
    );
    expect(getContextFileById).toHaveBeenCalledTimes(2);

    await act(async () => {
      resolveRead?.({ id: 'file-1', name: 'file-1.pdf' });
    });

    expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
      'data-detail-loaded',
      'true'
    );
  });

  it('closes a preview whose document cannot be read', async () => {
    (getContextFileById as jest.Mock).mockRejectedValueOnce(new Error('gone'));

    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
      </MemoryRouter>
    );

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-preview-file-id',
        ''
      )
    );

    expect(
      screen.queryByTestId('document-preview-panel')
    ).not.toBeInTheDocument();
  });

  // A memory previewed from a document can link the copy it was reused from; the page stays mounted.
  it('previews the document a link opens while another is previewed', async () => {
    (getContextFileById as jest.Mock).mockResolvedValue({
      id: 'file-2',
      name: 'file-2.pdf',
    });

    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
        <NavigateTo to="/context-center/documents?document=file-2" />
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-preview-file-id',
        'file-1'
      )
    );

    fireEvent.click(screen.getByTestId('navigate'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-preview-file-id',
        'file-2'
      )
    );

    expect(getContextFileById).toHaveBeenCalledWith('file-2');
  });
});

// Selection state (selectedIds) lives on the page and must be cleared when the
// visible context changes (folder navigation, search) and pruned when a
// selected row is deleted, so stale "ghost" ids can never drive bulk actions.
describe('ContextCenterDocumentsPage — selection', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetResourcePermission.mockResolvedValue({});
  });

  it('wires onClearSelection to empty the selection', async () => {
    renderPage();

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toBeInTheDocument()
    );

    fireEvent.click(screen.getByTestId('select-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        'file-1'
      )
    );

    fireEvent.click(screen.getByTestId('clear-selection-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        ''
      )
    );
  });

  it('clears selection when the selected folder changes', async () => {
    renderPage();

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toBeInTheDocument()
    );

    fireEvent.click(screen.getByTestId('select-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        'file-1'
      )
    );

    fireEvent.click(screen.getByTestId('select-folder-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        ''
      )
    );
  });

  it('clears selection when a search query is entered', async () => {
    renderPage();

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toBeInTheDocument()
    );

    fireEvent.click(screen.getByTestId('select-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        'file-1'
      )
    );

    fireEvent.click(screen.getByTestId('trigger-search-btn'));

    await act(async () => {
      jest.advanceTimersByTime(300);
    });

    expect(screen.getByTestId('documents-view')).toHaveAttribute(
      'data-selected-ids',
      ''
    );
  });

  it('prunes the deleted file id from selection on single-file delete', async () => {
    (deleteDriveFile as jest.Mock).mockResolvedValue(undefined);
    (listContextFiles as jest.Mock).mockResolvedValue({
      data: [
        { id: 'file-1', name: 'file-1.pdf' },
        { id: 'file-2', name: 'file-2.pdf' },
      ],
      paging: { total: 2 },
    });

    renderPage();

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toBeInTheDocument()
    );

    fireEvent.click(screen.getByTestId('select-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        'file-1'
      )
    );

    fireEvent.click(screen.getByTestId('delete-file-btn'));

    expect(screen.getByTestId('delete-modal')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('confirm-delete-btn'));
    });

    await waitFor(() =>
      expect(deleteDriveFile).toHaveBeenCalledWith('file-1', false)
    );

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-ids',
        ''
      )
    );
  });
});

describe('ContextCenterDocumentsPage — file writes', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetResourcePermission.mockResolvedValue({});
  });

  // A write response carries only stored fields; the row keeps what its list read computed.
  it('keeps the read-only fields of a file when a write returns it', async () => {
    (listContextFiles as jest.Mock).mockResolvedValue({
      data: [
        {
          id: 'file-1',
          name: 'file-1.pdf',
          folder: { id: 'folder-1', type: 'folder', name: 'finance' },
          memoryCount: 3,
          neverExtracted: true,
          processingStatus: 'Processed',
        },
      ],
      paging: { total: 1 },
    });

    renderPage();

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-first-file-never-extracted',
        'true'
      )
    );

    fireEvent.click(screen.getByTestId('update-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-first-file-visibility',
        'Private'
      )
    );
    const view = screen.getByTestId('documents-view');

    expect(view).toHaveAttribute('data-first-file-never-extracted', 'true');
    expect(view).toHaveAttribute('data-first-file-memory-count', '3');
    expect(view).toHaveAttribute('data-first-file-folder', 'finance');
  });
});

// An Extract response, or the read after one is refused, carries every field the list reads.
describe('ContextCenterDocumentsPage — extraction refreshes', () => {
  const notExtracted = {
    id: 'file-1',
    name: 'file-1.pdf',
    folder: { id: 'folder-1', type: 'folder', name: 'finance' },
    memoryCount: 3,
    neverExtracted: true,
    processingStatus: 'Processed',
  };

  beforeEach(() => {
    jest.clearAllMocks();
    mockGetResourcePermission.mockResolvedValue({});
    (listContextFiles as jest.Mock).mockResolvedValue({
      data: [notExtracted],
      paging: { total: 1 },
    });
  });

  // Unlike a metadata write's merge, the response replaces what the list read computed.
  it('replaces the row and its preview with the file a row extraction returns', async () => {
    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
        'data-file-status',
        'Processed'
      )
    );

    fireEvent.click(screen.getByTestId('refresh-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-first-file-never-extracted',
        'false'
      )
    );
    const view = screen.getByTestId('documents-view');

    expect(view).toHaveAttribute('data-first-file-status', 'ExtractingContext');
    expect(view).toHaveAttribute('data-first-file-memory-count', '0');
    expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
      'data-file-status',
      'ExtractingContext'
    );
  });

  it('replaces the row with the file the preview reads after its extraction is refused', async () => {
    render(
      <MemoryRouter
        initialEntries={['/context-center/documents?document=file-1']}>
        <ContextCenterDocumentsPage />
      </MemoryRouter>
    );

    fireEvent.click(await screen.findByTestId('preview-refresh-file-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-first-file-status',
        'Failed'
      )
    );

    expect(screen.getByTestId('documents-view')).toHaveAttribute(
      'data-first-file-never-extracted',
      'false'
    );
    expect(screen.getByTestId('document-preview-panel')).toHaveAttribute(
      'data-file-status',
      'Failed'
    );
  });
});

// Quick filters only exist on the `contextFile` search index, so an active filter routes the list
// through search (as on the Articles page) and clearing it returns to the REST list.
describe('ContextCenterDocumentsPage — quick filters', () => {
  const tagClause = {
    bool: { should: [{ term: { [EntityFields.TAG]: 'pii.sensitive' } }] },
  };
  const lastSearchRequest = () =>
    (searchQuery as jest.Mock).mock.calls.at(-1)?.[0];

  beforeEach(() => {
    jest.clearAllMocks();
    mockGetResourcePermission.mockResolvedValue({});
    (listContextFiles as jest.Mock).mockResolvedValue({
      data: [{ id: 'file-1', name: 'file-1.pdf' }],
      paging: { total: 1 },
    });
    (listFolders as jest.Mock).mockResolvedValue({
      data: [{ id: 'folder-1', name: 'finance', displayName: 'Finance' }],
      paging: { total: 1 },
    });
    (searchQuery as jest.Mock).mockResolvedValue({ hits: { hits: [] } });
  });

  it('routes a selected filter to the contextFile search index with its clause', async () => {
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));

    await waitFor(() => expect(searchQuery).toHaveBeenCalled());

    expect(screen.getByTestId('quick-filters')).toHaveAttribute(
      'data-index',
      'contextFile'
    );
    expect(lastSearchRequest()).toEqual(
      expect.objectContaining({
        pageNumber: 1,
        searchIndex: 'contextFile',
        queryFilter: { query: { bool: { must: [tagClause] } } },
      })
    );
  });

  it('puts the folder term in bool.must with the filter clause and scopes the facets to it', async () => {
    renderPage();

    fireEvent.click(await screen.findByTestId('select-folder-btn'));
    fireEvent.click(screen.getByTestId('select-tag-filter-btn'));

    const folderTerm = { term: { 'folder.id': 'folder-1' } };
    await waitFor(() =>
      expect(lastSearchRequest()?.queryFilter).toEqual({
        query: { bool: { must: [tagClause, folderTerm] } },
      })
    );

    expect(
      JSON.parse(
        screen
          .getByTestId('quick-filters')
          .getAttribute('data-default-query-filter') ?? 'null'
      )
    ).toEqual({ query: { bool: { must: [folderTerm] } } });
  });

  it('requests the next search page on scroll end', async () => {
    (searchQuery as jest.Mock).mockImplementation(({ pageNumber, pageSize }) =>
      Promise.resolve({
        hits: {
          total: { value: pageSize * 3 },
          hits: [{ _source: { id: `file-page-${pageNumber}` } }],
        },
      })
    );
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));

    await waitFor(() => expect(searchQuery).toHaveBeenCalled());
    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-loading',
        'false'
      )
    );

    expect(screen.getByTestId('documents-view')).toHaveAttribute(
      'data-file-count',
      '1'
    );

    fireEvent.click(screen.getByTestId('scroll-end-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-file-count',
        '2'
      )
    );

    expect(lastSearchRequest()).toEqual(
      expect.objectContaining({
        pageNumber: 2,
        queryFilter: { query: { bool: { must: [tagClause] } } },
      })
    );
  });

  it('steps back a page after a loaded row may have left the search results', async () => {
    (searchQuery as jest.Mock).mockImplementation(({ pageNumber, pageSize }) =>
      Promise.resolve({
        hits: {
          total: { value: pageSize * 3 },
          hits: [{ _source: { id: `file-page-${pageNumber}` } }],
        },
      })
    );
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));
    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-loading',
        'false'
      )
    );

    // An edit (e.g. a new tier) can take the row out of the filtered results, moving the rest up.
    fireEvent.click(screen.getByTestId('update-file-btn'));
    (searchQuery as jest.Mock).mockClear();
    await act(async () => {
      fireEvent.click(screen.getByTestId('scroll-end-btn'));
    });

    // The row stayed, so the stepped-back page holds nothing new: the same scroll goes on to page 2.
    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-file-count',
        '2'
      )
    );

    expect(
      (searchQuery as jest.Mock).mock.calls.map(([req]) => req.pageNumber)
    ).toEqual([1, 2]);
  });

  it('asks again for a search page that failed to load instead of skipping it', async () => {
    let failSecondPage = true;
    (searchQuery as jest.Mock).mockImplementation(
      ({ pageNumber, pageSize }) => {
        if (pageNumber === 2 && failSecondPage) {
          failSecondPage = false;

          return Promise.reject(new Error('boom'));
        }

        return Promise.resolve({
          hits: {
            total: { value: pageSize * 3 },
            hits: [{ _source: { id: `file-page-${pageNumber}` } }],
          },
        });
      }
    );
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));
    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-loading',
        'false'
      )
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('scroll-end-btn'));
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('scroll-end-btn'));
    });

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-file-count',
        '2'
      )
    );

    expect(lastSearchRequest()).toEqual(
      expect.objectContaining({ pageNumber: 2 })
    );
  });

  it('shows the no-results state, not onboarding or the empty folder, when a filter matches nothing', async () => {
    renderPage();

    fireEvent.click(await screen.findByTestId('select-folder-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-selected-folder-name',
        'Finance'
      )
    );

    fireEvent.click(screen.getByTestId('select-tag-filter-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-file-count',
        '0'
      )
    );

    expect(screen.getByTestId('documents-view')).toHaveAttribute(
      'data-selected-folder-name',
      ''
    );
    expect(
      screen.queryByText('label.your-files-ready-for-ai-retrieval')
    ).not.toBeInTheDocument();
  });

  it('keeps the list, not onboarding, when a filter matches nothing and there are no folders', async () => {
    (listFolders as jest.Mock).mockResolvedValue({
      data: [],
      paging: { total: 0 },
    });
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));

    await waitFor(() =>
      expect(screen.getByTestId('documents-view')).toHaveAttribute(
        'data-file-count',
        '0'
      )
    );

    expect(screen.getByTestId('documents-toolbar')).toBeInTheDocument();
  });

  it('returns to the REST list when the filters are cleared', async () => {
    renderPage();

    fireEvent.click(await screen.findByTestId('select-tag-filter-btn'));

    await waitFor(() => expect(searchQuery).toHaveBeenCalledTimes(1));
    (listContextFiles as jest.Mock).mockClear();

    fireEvent.click(screen.getByTestId('clear-filters-btn'));

    await waitFor(() => expect(listContextFiles).toHaveBeenCalled());

    expect(searchQuery).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('clear-filters-btn')).not.toBeInTheDocument();
  });
});
