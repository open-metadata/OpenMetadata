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
import { act, renderHook, waitFor } from '@testing-library/react';
import { useWebSocketConnector } from '../../../context/WebSocketProvider/WebSocketProvider';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { Status } from '../../../generated/type/bulkOperationResult';
import {
  addAssetsToDataProduct,
  addInputPortsToDataProduct,
  addOutputPortsToDataProduct,
  getDataProductByName,
} from '../../../rest/dataProductAPI';
import { addAssetsToDomain, getDomainByName } from '../../../rest/domainAPI';
import {
  addAssetsToGlossaryTerm,
  getGlossaryTermByFQN,
} from '../../../rest/glossaryAPI';
import { getMetricByFqn } from '../../../rest/metricsAPI';
import { addMetricTabAssets } from '../../../rest/metricTabsAPI';
import { searchQuery, searchQueryPost } from '../../../rest/searchAPI';
import { addAssetsToTags, getTagByFqn } from '../../../rest/tagAPI';
import { getAssetsPageQuickFilters } from '../../../utils/AdvancedSearchPureUtils';
import { getDomainDryRunImpacts } from '../../../utils/Domain/DomainDryRunUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useAssetSelectionState } from './useAssetSelectionState';

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
  searchQueryPost: jest.fn(),
}));

jest.mock('../../../rest/domainAPI', () => ({
  getDomainByName: jest.fn(),
  addAssetsToDomain: jest.fn(),
}));

jest.mock('../../../rest/dataProductAPI', () => ({
  getDataProductByName: jest.fn(),
  addAssetsToDataProduct: jest.fn(),
  addInputPortsToDataProduct: jest.fn(),
  addOutputPortsToDataProduct: jest.fn(),
}));

jest.mock('../../../rest/glossaryAPI', () => ({
  getGlossaryTermByFQN: jest.fn(),
  addAssetsToGlossaryTerm: jest.fn(),
}));

jest.mock('../../../rest/tagAPI', () => ({
  getTagByFqn: jest.fn(),
  addAssetsToTags: jest.fn(),
}));

jest.mock('../../../rest/metricsAPI', () => ({
  getMetricByFqn: jest.fn(),
}));

jest.mock('../../../rest/metricTabsAPI', () => ({
  addMetricTabAssets: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../utils/AdvancedSearchPureUtils', () => ({
  getAssetsPageQuickFilters: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../utils/Domain/DomainDryRunUtils', () => ({
  getDomainDryRunImpacts: jest.fn().mockReturnValue([]),
}));

const mockSocket = {
  on: jest.fn(),
  off: jest.fn(),
};

jest.mock('../../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(),
}));

const buildHit = (id: string) => ({
  _id: id,
  _index: 'index',
  _source: { id, name: id, entityType: 'table' },
});

const buildSearchResponse = (hits: unknown[], total = hits.length) => ({
  hits: { hits, total: { value: total } },
  aggregations: {},
});

describe('useAssetSelectionState', () => {
  const mockOnSave = jest.fn();
  const mockOnCancel = jest.fn();

  beforeEach(() => {
    jest.clearAllMocks();
    (useWebSocketConnector as jest.Mock).mockReturnValue({
      socket: mockSocket,
    });
    (searchQuery as jest.Mock).mockResolvedValue(buildSearchResponse([]));
    (searchQueryPost as jest.Mock).mockResolvedValue(buildSearchResponse([]));
    (getGlossaryTermByFQN as jest.Mock).mockResolvedValue({
      id: 'glossary-term-id',
      fullyQualifiedName: 'glossary.term',
    });
    (getDomainByName as jest.Mock).mockResolvedValue({
      id: 'domain-id',
      fullyQualifiedName: 'domain.name',
    });
    (getDataProductByName as jest.Mock).mockResolvedValue({
      id: 'data-product-id',
      fullyQualifiedName: 'data.product',
    });
    (getTagByFqn as jest.Mock).mockResolvedValue({
      id: 'tag-id',
      fullyQualifiedName: 'tag.name',
    });
    (getMetricByFqn as jest.Mock).mockResolvedValue({
      id: 'metric-id',
      fullyQualifiedName: 'revenue',
    });
  });

  const renderAssetSelectionState = (
    overrides: Partial<Parameters<typeof useAssetSelectionState>[0]> = {}
  ) =>
    renderHook(() =>
      useAssetSelectionState({
        entityFqn: 'glossary.term',
        open: true,
        type: AssetsOfEntity.GLOSSARY,
        variant: 'modal',
        onSave: mockOnSave,
        onCancel: mockOnCancel,
        ...overrides,
      })
    );

  it('should fetch entities on mount when open is true', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1'), buildHit('2')], 2)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(2);
    });

    expect(searchQuery).toHaveBeenCalledWith(
      expect.objectContaining({
        pageNumber: 1,
        pageSize: 25,
        query: '',
        includeDeleted: false,
      })
    );
    expect(result.current.totalCount).toBe(2);
  });

  it('should not fetch entities when open is false', async () => {
    renderAssetSelectionState({ open: false });

    await waitFor(() => {
      expect(searchQuery).not.toHaveBeenCalled();
    });
  });

  it('should use DATA_ASSET search index for glossary type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.GLOSSARY });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({ searchIndex: SearchIndex.DATA_ASSET })
      );
    });
  });

  it('should use DATA_ASSET search index for metric type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.METRIC });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({ searchIndex: SearchIndex.DATA_ASSET })
      );
    });
  });

  it('gives the quick filters the caller exclusions and the list index', () => {
    const excludeGlossaryTerms = {
      query: {
        bool: { must_not: [{ term: { entityType: 'glossaryTerm' } }] },
      },
    };
    const { result } = renderAssetSelectionState({
      type: AssetsOfEntity.METRIC,
      queryFilter: excludeGlossaryTerms,
    });

    expect(result.current.assetsFilter).toEqual(excludeGlossaryTerms);
    expect(result.current.activeFilter).toBe(SearchIndex.DATA_ASSET);
  });

  it('routes the search through POST /search/query when useQueryPost is set', async () => {
    // A metric with hundreds of linked assets embeds every id in a `must_not` `ids`
    // filter, which overflows the GET request-line size limit. The POST-body variant
    // carries the same filter in the body so the URL stays small.
    (searchQueryPost as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('post-1')], 1)
    );

    const { result } = renderAssetSelectionState({ useQueryPost: true });

    await waitFor(() => {
      expect(result.current.items).toHaveLength(1);
    });

    expect(searchQueryPost).toHaveBeenCalledWith(
      expect.objectContaining({
        pageNumber: 1,
        pageSize: 25,
        query: '',
        includeDeleted: false,
      })
    );
    // The GET path must NOT be used when the caller opts into POST.
    expect(searchQuery).not.toHaveBeenCalled();
  });

  it('uses the GET path when useQueryPost is not set', async () => {
    // Non-metric callers keep the existing GET behavior — explicit no-regression guard.
    renderAssetSelectionState();

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalled();
    });

    expect(searchQueryPost).not.toHaveBeenCalled();
  });

  it.each([
    AssetsOfEntity.DATA_PRODUCT_INPUT_PORT,
    AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT,
  ])('leaves columns out of the %s picker', async (type) => {
    renderAssetSelectionState({ type });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalled();
    });
    const { queryFilter } = (searchQuery as jest.Mock).mock.calls[0][0];

    expect(queryFilter.query.bool.must_not).toEqual(
      expect.arrayContaining([{ term: { entityType: 'tableColumn' } }])
    );
  });

  it('keeps columns in the glossary picker', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.GLOSSARY });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalled();
    });

    expect(
      JSON.stringify((searchQuery as jest.Mock).mock.calls[0][0])
    ).not.toContain('tableColumn');
  });

  it('should use ALL search index for domain type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.DOMAIN });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({ searchIndex: SearchIndex.ALL })
      );
    });
  });

  it('should fetch the current glossary term for GLOSSARY type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.GLOSSARY });

    await waitFor(() => {
      expect(getGlossaryTermByFQN).toHaveBeenCalledWith(
        'glossary.term',
        expect.anything()
      );
    });
  });

  it('should fetch the current domain for DOMAIN type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.DOMAIN });

    await waitFor(() => {
      expect(getDomainByName).toHaveBeenCalledWith('glossary.term');
    });
  });

  it('should fetch the current data product for DATA_PRODUCT type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.DATA_PRODUCT });

    await waitFor(() => {
      expect(getDataProductByName).toHaveBeenCalledWith(
        'glossary.term',
        expect.anything()
      );
    });
  });

  it('should fetch the current tag for TAG type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.TAG });

    await waitFor(() => {
      expect(getTagByFqn).toHaveBeenCalledWith('glossary.term');
    });
  });

  it('should fetch the current metric for METRIC type', async () => {
    renderAssetSelectionState({ type: AssetsOfEntity.METRIC });

    await waitFor(() => {
      expect(getMetricByFqn).toHaveBeenCalledWith('glossary.term');
    });
  });

  it('should toggle item selection on handleCardClick', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1')], 1)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(1);
    });

    act(() => {
      result.current.handleCardClick({ id: '1', entityType: 'table' } as never);
    });

    expect(result.current.selectedItems?.has('1')).toBe(true);

    act(() => {
      result.current.handleCardClick({ id: '1', entityType: 'table' } as never);
    });

    expect(result.current.selectedItems?.has('1')).toBe(false);
  });

  it('should select all loaded items when onSelectAll(true) is called', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1'), buildHit('2')], 2)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(2);
    });

    act(() => {
      result.current.onSelectAll(true);
    });

    expect(result.current.selectedItems?.size).toBe(2);
  });

  it('should clear selection when onSelectAll(false) is called', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1')], 1)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(1);
    });

    act(() => {
      result.current.onSelectAll(true);
    });

    expect(result.current.selectedItems?.size).toBe(1);

    act(() => {
      result.current.onSelectAll(false);
    });

    expect(result.current.selectedItems?.size).toBe(0);
  });

  it('should fetch the next page on scroll near the bottom when more items remain', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1')], 5)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(1);
    });

    (searchQuery as jest.Mock).mockClear();

    act(() => {
      result.current.onScroll({
        currentTarget: {
          scrollHeight: 500,
          scrollTop: 470,
          clientHeight: 100,
        },
      } as never);
    });

    await waitFor(() => {
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({ pageNumber: 2 })
      );
    });
  });

  it('should not fetch more when all items are already loaded', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      buildSearchResponse([buildHit('1')], 1)
    );

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.items).toHaveLength(1);
    });

    (searchQuery as jest.Mock).mockClear();

    act(() => {
      result.current.onScroll({
        currentTarget: {
          scrollHeight: 500,
          scrollTop: 470,
          clientHeight: 100,
        },
      } as never);
    });

    expect(searchQuery).not.toHaveBeenCalled();
  });

  it('should update filters and derive quickFilterQuery on handleQuickFiltersValueSelect', async () => {
    (getAssetsPageQuickFilters as jest.Mock).mockReturnValue([
      { key: 'entityType', value: [] },
    ]);

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.filters).toHaveLength(1);
    });

    act(() => {
      result.current.handleQuickFiltersValueSelect({
        key: 'entityType',
        value: [{ key: 'table', label: 'Table' }],
      } as never);
    });

    expect(
      result.current.filters.find((f) => f.key === 'entityType')?.value
    ).toHaveLength(1);
  });

  it('should clear all filter values and quickFilterQuery on clearFilters', async () => {
    (getAssetsPageQuickFilters as jest.Mock).mockReturnValue([
      { key: 'entityType', value: [] },
    ]);

    const { result } = renderAssetSelectionState();

    await waitFor(() => {
      expect(result.current.filters).toHaveLength(1);
    });

    act(() => {
      result.current.handleQuickFiltersValueSelect({
        key: 'entityType',
        value: [{ key: 'table', label: 'Table' }],
      } as never);
    });

    act(() => {
      result.current.clearFilters();
    });

    expect(result.current.quickFilterQuery).toBeUndefined();
    expect(result.current.filters.every((f) => f?.value?.length === 0)).toBe(
      true
    );
  });

  describe('exact name', () => {
    const exactNameClause = (value: string) => ({
      term: { 'name.keyword': { value, case_insensitive: true } },
    });

    const lastSearchRequest = () =>
      (searchQuery as jest.Mock).mock.calls.at(-1)[0];

    const renderWithExactName = async (
      search: string,
      overrides: Parameters<typeof renderAssetSelectionState>[0] = {}
    ) => {
      const rendered = renderAssetSelectionState(overrides);

      await act(async () => {
        rendered.result.current.setSearch(search);
        rendered.result.current.onExactNameChange(true);
      });

      return rendered;
    };

    it('searches loosely until it is turned on', async () => {
      const { result } = renderAssetSelectionState();

      await act(async () => {
        result.current.setSearch('item_value');
      });

      expect(result.current.isExactName).toBe(false);
      expect(lastSearchRequest().query).toBe('item_value');
      expect(JSON.stringify(lastSearchRequest())).not.toContain('name.keyword');
    });

    it('matches the trimmed name as a filter instead of a relevance query', async () => {
      await renderWithExactName('  item_value ');

      expect(lastSearchRequest()).toEqual(
        expect.objectContaining({
          pageNumber: 1,
          query: '',
          queryFilter: {
            query: { bool: { must: [exactNameClause('item_value')] } },
          },
        })
      );
    });

    it('keeps the filters of the picker next to the name filter', async () => {
      const linkedAssets = { term: { 'tags.tagFQN': 'glossary.term' } };
      await renderWithExactName('item_value', {
        type: AssetsOfEntity.DATA_PRODUCT_INPUT_PORT,
        queryFilter: { query: { bool: { must_not: [linkedAssets] } } },
      });

      expect(lastSearchRequest().queryFilter).toEqual({
        query: {
          bool: {
            must: [exactNameClause('item_value')],
            must_not: [linkedAssets, { term: { entityType: 'tableColumn' } }],
          },
        },
      });
    });

    it('lists every asset while the search is blank', async () => {
      await renderWithExactName('   ');

      expect(JSON.stringify(lastSearchRequest())).not.toContain('name.keyword');
    });

    it('goes back to the loose search when it is turned off', async () => {
      const { result } = await renderWithExactName('item_value');

      await act(async () => {
        result.current.onExactNameChange(false);
      });

      expect(lastSearchRequest().query).toBe('item_value');
      expect(lastSearchRequest().queryFilter).toBeUndefined();
    });

    it('keeps matching the exact name on the next pages', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 5)
      );
      const { result } = await renderWithExactName('item_value');

      await act(async () => {
        result.current.onScroll({
          currentTarget: {
            scrollHeight: 500,
            scrollTop: 470,
            clientHeight: 100,
          },
        } as never);
      });

      expect(lastSearchRequest()).toEqual(
        expect.objectContaining({
          pageNumber: 2,
          query: '',
          queryFilter: {
            query: { bool: { must: [exactNameClause('item_value')] } },
          },
        })
      );
    });

    it('drops the loose matches that were selected before it was turned on', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('item_value_adjusted')])
      );
      const { result } = renderAssetSelectionState();
      await waitFor(() => {
        expect(result.current.items).toHaveLength(1);
      });

      act(() => {
        result.current.onSelectAll(true);
      });
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('item_value')])
      );
      await act(async () => {
        result.current.setSearch('item_value');
        result.current.onExactNameChange(true);
      });
      act(() => {
        result.current.onSelectAll(true);
      });

      expect([...(result.current.selectedItems?.keys() ?? [])]).toEqual([
        'item_value',
      ]);
    });

    it('ignores a loose search that answers after the exact one', async () => {
      const { result } = renderAssetSelectionState();
      await waitFor(() => {
        expect(result.current.isLoading).toBe(false);
      });

      const looseResponse = Promise.withResolvers<unknown>();
      const exactResponse = Promise.withResolvers<unknown>();
      (searchQuery as jest.Mock)
        .mockReturnValueOnce(looseResponse.promise)
        .mockReturnValueOnce(exactResponse.promise);

      act(() => {
        result.current.setSearch('item_value');
      });
      act(() => {
        result.current.onExactNameChange(true);
      });
      await act(async () => {
        exactResponse.resolve(buildSearchResponse([buildHit('item_value')]));
      });
      await act(async () => {
        looseResponse.resolve(
          buildSearchResponse([
            buildHit('item_value'),
            buildHit('item_value_adjusted'),
          ])
        );
      });

      expect(result.current.items.map(({ _id }) => _id)).toEqual([
        'item_value',
      ]);
      expect(result.current.totalCount).toBe(1);
    });

    it('lists nothing when the exact search fails', async () => {
      (searchQuery as jest.Mock).mockResolvedValueOnce(
        buildSearchResponse([buildHit('item_value_adjusted')])
      );
      const { result } = renderAssetSelectionState();
      await waitFor(() => {
        expect(result.current.items).toHaveLength(1);
      });

      const error = new Error('search failed');
      (searchQuery as jest.Mock).mockRejectedValue(error);
      await act(async () => {
        result.current.setSearch('item_value');
        result.current.onExactNameChange(true);
      });

      expect(result.current.items).toEqual([]);
      expect(result.current.totalCount).toBe(0);
      expect(result.current.isLoading).toBe(false);
      expect(showErrorToast).toHaveBeenCalledWith(error);
    });

    it('keeps the listed assets when the next page fails', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 5)
      );
      const { result } = await renderWithExactName('item_value');

      (searchQuery as jest.Mock).mockRejectedValue(new Error('search failed'));
      await act(async () => {
        result.current.onScroll({
          currentTarget: {
            scrollHeight: 500,
            scrollTop: 470,
            clientHeight: 100,
          },
        } as never);
      });

      expect(result.current.items).toHaveLength(1);
      expect(showErrorToast).toHaveBeenCalledTimes(1);
    });

    it('stays loading until the exact search answers', async () => {
      const { result } = renderAssetSelectionState();
      await waitFor(() => {
        expect(result.current.isLoading).toBe(false);
      });

      const looseResponse = Promise.withResolvers<unknown>();
      const exactResponse = Promise.withResolvers<unknown>();
      (searchQuery as jest.Mock)
        .mockReturnValueOnce(looseResponse.promise)
        .mockReturnValueOnce(exactResponse.promise);

      act(() => {
        result.current.setSearch('item_value');
      });
      act(() => {
        result.current.onExactNameChange(true);
      });
      await act(async () => {
        looseResponse.resolve(buildSearchResponse([]));
      });

      expect(result.current.isLoading).toBe(true);

      await act(async () => {
        exactResponse.resolve(buildSearchResponse([]));
      });

      expect(result.current.isLoading).toBe(false);
    });
  });

  describe('save flow', () => {
    beforeEach(() => {
      jest.useFakeTimers();
    });

    afterEach(() => {
      jest.useRealTimers();
    });

    const selectOneItem = async (
      result: ReturnType<typeof renderAssetSelectionState>['result']
    ) => {
      await waitFor(() => {
        expect(result.current.items).toHaveLength(1);
      });

      act(() => {
        result.current.handleCardClick({
          id: '1',
          entityType: 'table',
        } as never);
      });
    };

    it('should save glossary assets and call onSave/onCancel after success', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addAssetsToGlossaryTerm).toHaveBeenCalled();

      await act(async () => {
        jest.advanceTimersByTime(500);
      });

      await waitFor(() => {
        expect(mockOnSave).toHaveBeenCalled();
        expect(mockOnCancel).toHaveBeenCalled();
      });
    });

    it('should not call onSave/onCancel when unmounted during the index wait', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result, unmount } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(result.current.isRefreshPending).toBe(true);

      unmount();

      await act(async () => {
        jest.advanceTimersByTime(500);
      });

      expect(mockOnSave).not.toHaveBeenCalled();
      expect(mockOnCancel).not.toHaveBeenCalled();
    });

    it('should not call onSave/onCancel when the save answers after unmount', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      let answer: ((value: unknown) => void) | undefined;
      (addAssetsToGlossaryTerm as jest.Mock).mockReturnValue(
        new Promise((resolve) => {
          answer = resolve;
        })
      );

      const { result, unmount } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      act(() => {
        result.current.onSaveAction();
      });

      await waitFor(() => expect(addAssetsToGlossaryTerm).toHaveBeenCalled());

      unmount();

      await act(async () => {
        answer?.({ status: Status.Success });
      });
      await act(async () => {
        jest.advanceTimersByTime(500);
      });

      expect(mockOnSave).not.toHaveBeenCalled();
      expect(mockOnCancel).not.toHaveBeenCalled();
    });

    it('should not call onSave/onCancel when a job reported early answers after unmount', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      let answer: ((value: unknown) => void) | undefined;
      (addAssetsToGlossaryTerm as jest.Mock).mockReturnValue(
        new Promise((resolve) => {
          answer = resolve;
        })
      );

      const { result, unmount } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      act(() => {
        result.current.onSaveAction();
      });

      await waitFor(() => expect(addAssetsToGlossaryTerm).toHaveBeenCalled());

      const handler = mockSocket.on.mock.calls[0][1];
      act(() => {
        handler(
          JSON.stringify({
            jobId: 'job-1',
            status: 'COMPLETED',
            result: { status: 'success' },
          })
        );
      });

      unmount();

      await act(async () => {
        answer?.({ jobId: 'job-1', message: 'started' });
      });

      expect(mockOnSave).not.toHaveBeenCalled();
      expect(mockOnCancel).not.toHaveBeenCalled();
    });

    it('should save data product assets via addAssetsToDataProduct', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToDataProduct as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DATA_PRODUCT,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addAssetsToDataProduct).toHaveBeenCalledWith(
        'data.product',
        expect.any(Array)
      );
    });

    it('should save input ports via addInputPortsToDataProduct', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addInputPortsToDataProduct as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DATA_PRODUCT_INPUT_PORT,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addInputPortsToDataProduct).toHaveBeenCalledWith(
        'data.product',
        expect.any(Array)
      );
    });

    it('should save output ports via addOutputPortsToDataProduct', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addOutputPortsToDataProduct as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addOutputPortsToDataProduct).toHaveBeenCalledWith(
        'data.product',
        expect.any(Array)
      );
    });

    it('should save tag assets via addAssetsToTags', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToTags as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.TAG,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addAssetsToTags).toHaveBeenCalledWith('tag-id', expect.any(Array));
    });

    it('should link metric assets via addMetricTabAssets', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addMetricTabAssets as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.METRIC,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addMetricTabAssets).toHaveBeenCalledWith('revenue', [
        expect.objectContaining({ id: '1', type: 'table' }),
      ]);
    });

    it('should set failedStatus when the save response is not successful', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      const failedResult = {
        status: Status.Failure,
        failedRequest: [{ request: { id: '1' }, message: 'could not save' }],
      };
      (addAssetsToGlossaryTerm as jest.Mock).mockResolvedValue(failedResult);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.failedStatus).toEqual(failedResult);
      });

      expect(result.current.getErrorStatusAndMessage('1')).toEqual({
        isError: true,
        errorMessage: 'could not save',
      });
      expect(mockOnSave).not.toHaveBeenCalled();
    });

    it('should set assetJobResponse when the save response is a bulk job', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockResolvedValue({
        jobId: 'job-1',
        message: 'started',
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.assetJobResponse).toEqual({
          jobId: 'job-1',
          message: 'started',
        });
      });
    });

    it('should show a drawer-specific toast when save throws in drawer variant', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockRejectedValue(
        new Error('network error')
      );

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
        variant: 'drawer',
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(
          expect.anything(),
          'server.add-entity-error'
        );
      });
    });

    it('shows each rejected row inline instead of a toast when the whole bulk add is rejected', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockRejectedValue({
        response: {
          status: 400,
          data: {
            status: 'failure',
            failedRequest: [
              {
                request: { id: '1' },
                message:
                  "Asset 'db.customers' is already an input port of this data product; an asset cannot be both an input and an output port",
              },
            ],
          },
        },
      });

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
        variant: 'drawer',
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.getErrorStatusAndMessage('1')).toEqual({
          isError: true,
          errorMessage:
            "Asset 'db.customers' is already an input port of this data product; an asset cannot be both an input and an output port",
        });
      });

      expect(showErrorToast).not.toHaveBeenCalled();
    });

    it('should show a raw error toast when save throws in modal variant', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      const error = new Error('network error');
      (addAssetsToGlossaryTerm as jest.Mock).mockRejectedValue(error);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.GLOSSARY,
        variant: 'modal',
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(showErrorToast).toHaveBeenCalledWith(error);
      });
    });

    it('should perform a domain dry run first and stop when there are impacts', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToDomain as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });
      (getDomainDryRunImpacts as jest.Mock).mockReturnValue([
        { request: { id: '1' } },
      ]);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DOMAIN,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addAssetsToDomain).toHaveBeenCalledWith(
        'domain.name',
        expect.any(Array),
        { dryRun: true }
      );
      expect(addAssetsToDomain).toHaveBeenCalledTimes(1);

      await waitFor(() => {
        expect(result.current.dryRunWarnings).toEqual([
          { request: { id: '1' } },
        ]);
      });
    });

    it('should save directly when the domain dry run has no impacts', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToDomain as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });
      (getDomainDryRunImpacts as jest.Mock).mockReturnValue([]);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DOMAIN,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      expect(addAssetsToDomain).toHaveBeenCalledTimes(2);
      expect(addAssetsToDomain).toHaveBeenLastCalledWith(
        'domain.name',
        expect.any(Array)
      );
    });

    it('should confirm the domain move using pending entities and clear warnings', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToDomain as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });
      (getDomainDryRunImpacts as jest.Mock).mockReturnValue([
        { request: { id: '1' } },
      ]);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DOMAIN,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.dryRunWarnings).toBeDefined();
      });

      (addAssetsToDomain as jest.Mock).mockClear();

      let confirmPromise: Promise<void> | undefined;
      act(() => {
        confirmPromise = result.current.confirmDomainAssetMove();
      });

      await waitFor(() => {
        expect(addAssetsToDomain).toHaveBeenCalledWith(
          'domain.name',
          expect.any(Array)
        );
      });

      await act(async () => {
        jest.advanceTimersByTime(500);
        await confirmPromise;
      });

      expect(result.current.dryRunWarnings).toBeUndefined();
    });

    it('should cancel the domain move without calling the API', async () => {
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToDomain as jest.Mock).mockResolvedValue({
        status: Status.Success,
      });
      (getDomainDryRunImpacts as jest.Mock).mockReturnValue([
        { request: { id: '1' } },
      ]);

      const { result } = renderAssetSelectionState({
        type: AssetsOfEntity.DOMAIN,
      });

      await selectOneItem(result);

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.dryRunWarnings).toBeDefined();
      });

      (addAssetsToDomain as jest.Mock).mockClear();

      act(() => {
        result.current.cancelDomainAssetMove();
      });

      expect(addAssetsToDomain).not.toHaveBeenCalled();
      expect(result.current.dryRunWarnings).toBeUndefined();
    });
  });

  describe('websocket bulk assets channel', () => {
    // Every case below goes through a job this hook actually started, since the
    // listener now matches on jobId.
    const startBulkJob = async (
      result: ReturnType<typeof renderAssetSelectionState>['result']
    ) => {
      await waitFor(() => {
        expect(result.current.items).toHaveLength(1);
      });

      act(() => {
        result.current.handleCardClick({
          id: '1',
          entityType: 'table',
        } as never);
      });

      await act(async () => {
        result.current.onSaveAction();
      });

      await waitFor(() => {
        expect(result.current.assetJobResponse).toEqual({ jobId: 'job-1' });
      });
    };

    beforeEach(() => {
      jest.useFakeTimers();
      (searchQuery as jest.Mock).mockResolvedValue(
        buildSearchResponse([buildHit('1')], 1)
      );
      (addAssetsToGlossaryTerm as jest.Mock).mockResolvedValue({
        jobId: 'job-1',
      });
    });

    afterEach(() => {
      jest.useRealTimers();
    });

    it('should register and unregister the BULK_ASSETS_CHANNEL listener', () => {
      const { unmount } = renderAssetSelectionState();

      expect(mockSocket.on).toHaveBeenCalledWith(
        'bulkAssetsChannel',
        expect.any(Function)
      );

      unmount();

      expect(mockSocket.off).toHaveBeenCalledWith('bulkAssetsChannel');
    });

    it('should call onSave/onCancel when a COMPLETED success activity arrives', async () => {
      const { result } = renderAssetSelectionState();
      await startBulkJob(result);

      const handler = mockSocket.on.mock.calls[0][1];

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'job-1',
            status: 'COMPLETED',
            result: { status: 'success' },
          })
        );
      });

      await waitFor(() => {
        expect(mockOnSave).toHaveBeenCalled();
        expect(mockOnCancel).toHaveBeenCalled();
      });

      expect(result.current.assetJobResponse).toBeUndefined();
    });

    it('should set failedStatus when a COMPLETED failure activity arrives', async () => {
      const { result } = renderAssetSelectionState();
      await startBulkJob(result);

      const handler = mockSocket.on.mock.calls[0][1];
      const failureResult = { status: 'failure', failedRequest: [] };

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'job-1',
            status: 'COMPLETED',
            result: failureResult,
          })
        );
      });

      await waitFor(() => {
        expect(result.current.failedStatus).toEqual(failureResult);
      });
    });

    it('should set exportJob and clear assetJobResponse when a FAILED activity arrives', async () => {
      const { result } = renderAssetSelectionState();
      await startBulkJob(result);

      const handler = mockSocket.on.mock.calls[0][1];

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'job-1',
            status: 'FAILED',
            error: 'job failed',
          })
        );
      });

      await waitFor(() => {
        expect(result.current.exportJob).toEqual(
          expect.objectContaining({ status: 'FAILED' })
        );
      });

      expect(result.current.assetJobResponse).toBeUndefined();
    });

    it('should ignore an activity for a job this hook did not start', async () => {
      const { result } = renderAssetSelectionState();
      await startBulkJob(result);

      const handler = mockSocket.on.mock.calls[0][1];

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'someone-elses-job',
            status: 'COMPLETED',
            result: { status: 'success' },
          })
        );
      });

      expect(mockOnSave).not.toHaveBeenCalled();
      expect(mockOnCancel).not.toHaveBeenCalled();
      expect(result.current.assetJobResponse).toEqual({ jobId: 'job-1' });
    });

    it('should handle our own terminal event that beats the save response', async () => {
      // The server queues the job before it writes the response, so a small job
      // can report COMPLETED while the hook still has no job id to match on.
      let resolveSave!: (value: unknown) => void;
      (addAssetsToGlossaryTerm as jest.Mock).mockReturnValue(
        new Promise((resolve) => {
          resolveSave = resolve;
        })
      );

      const { result } = renderAssetSelectionState();

      await waitFor(() => {
        expect(result.current.items).toHaveLength(1);
      });

      act(() => {
        result.current.handleCardClick({
          id: '1',
          entityType: 'table',
        } as never);
      });

      act(() => {
        result.current.onSaveAction();
      });

      const handler = mockSocket.on.mock.calls[0][1];

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'job-1',
            status: 'COMPLETED',
            result: { status: 'success' },
          })
        );
      });

      expect(mockOnSave).not.toHaveBeenCalled();

      await act(async () => {
        resolveSave({ jobId: 'job-1' });
      });

      await waitFor(() => {
        expect(mockOnSave).toHaveBeenCalled();
        expect(mockOnCancel).toHaveBeenCalled();
      });

      // Replayed, not parked in the in-progress state waiting for an event that
      // has already been and gone.
      expect(result.current.assetJobResponse).toBeUndefined();
    });

    it('should ignore an activity when no job is in flight', async () => {
      const { result } = renderAssetSelectionState();

      await waitFor(() => {
        expect(mockSocket.on).toHaveBeenCalled();
      });

      const handler = mockSocket.on.mock.calls[0][1];

      act(() => {
        handler(
          JSON.stringify({
            jobId: 'someone-elses-job',
            status: 'COMPLETED',
            result: { status: 'success' },
          })
        );
      });

      expect(mockOnSave).not.toHaveBeenCalled();
      expect(mockOnCancel).not.toHaveBeenCalled();
      expect(result.current.failedStatus).toBeUndefined();
    });
  });
});
