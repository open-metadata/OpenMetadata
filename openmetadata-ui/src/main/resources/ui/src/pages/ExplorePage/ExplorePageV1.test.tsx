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
import { act, render, screen, waitFor } from '@testing-library/react';
import React from 'react';
import { useNavigate } from 'react-router-dom';
import {
  ExploreProps,
  ExploreQuickFilterField,
} from '../../components/Explore/ExplorePage.interface';
import ExploreV1 from '../../components/ExploreV1/ExploreV1.component';
import { SearchIndex } from '../../enums/search.enum';
import { useCurrentUserPreferences } from '../../hooks/currentUserStore/useCurrentUserStore';
import { useIsAiMode } from '../../hooks/useAppMode';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { useExploreCache } from '../../hooks/useExploreCache';
import { searchEntityTypeCounts, searchQuery } from '../../rest/searchAPI';
import { getExploreTabPath } from '../../utils/RouterUtils';
import ExplorePageV1 from './ExplorePageV1.component';

const mockHandlePageChange = jest.fn();
const mockHandlePageSizeChange = jest.fn();
const mockLocation = { pathname: 'pathname', search: '' };

jest.mock('../../rest/searchAPI');
jest.mock('../../utils/ToastUtils');

jest.mock(
  '../../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.component',
  () => ({
    AdvanceSearchProvider: ({ children }: { children: React.ReactNode }) => (
      <div data-testid="advance-search-provider-mock">{children}</div>
    ),
    useAdvanceSearch: jest.fn().mockImplementation(() => ({
      toggleModal: jest.fn(),
      sqlQuery: '',
      onResetAllFilters: jest.fn(),
    })),
  })
);

jest.mock('../../hoc/withPageLayout', () => ({
  withPageLayout: jest.fn().mockImplementation((Component) => Component),
}));

jest.mock('../../components/ExploreV1/ExploreV1.component', () => {
  return jest.fn().mockReturnValue(<p>ExploreV1</p>);
});

jest.mock(
  '../../components/discovery/explore/ExploreHeader/ExploreSearchCard',
  () => ({
    ExploreSearchCard: () => (
      <div data-testid="explore-search-card">Explore search</div>
    ),
  })
);

jest.mock('../../hooks/useAppMode', () => ({
  useIsAiMode: jest.fn(() => false),
}));

jest.mock('../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockImplementation(() => ({
    searchCriteria: '',
  })),
}));

jest.mock('../../hooks/useCustomLocation/useCustomLocation', () => {
  return jest.fn().mockImplementation(() => mockLocation);
});

jest.mock('../../hooks/currentUserStore/useCurrentUserStore', () => ({
  useCurrentUserPreferences: jest.fn(() => ({
    preferences: {
      globalPageSize: 25,
    },
  })),
}));

// Opt one case onto the real hook, so what it writes to the shared URL can be asserted rather
// than which callback it reached for.
let mockUseRealPaging = false;

jest.mock('../../hooks/paging/usePaging', () => ({
  usePaging: jest.fn((defaultPageSize?: number, pageSizeOptions?: number[]) =>
    mockUseRealPaging
      ? jest
          .requireActual('../../hooks/paging/usePaging')
          .usePaging(defaultPageSize, pageSizeOptions)
      : {
          currentPage: 3,
          handlePageChange: mockHandlePageChange,
          handlePageSizeChange: mockHandlePageSizeChange,
          pageSize: 25,
        }
  ),
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockImplementation(() => {
    return {
      tab: 'tables',
    };
  }),
  useNavigate: jest.fn(),
}));

const mockProps = {
  pageTitle: 'explore',
};

describe('ExplorePageV1', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useExploreCache.getState().clearCache();
    mockLocation.pathname = 'pathname';
    mockLocation.search = '';
    (useCustomLocation as jest.Mock).mockImplementation(() => mockLocation);
    (useCurrentUserPreferences as jest.Mock).mockReturnValue({
      preferences: {
        globalPageSize: 25,
      },
      // The real hook persists the size it settles on; without this the case that drives it
      // would fail on a missing setter rather than on what it wrote.
      setPreference: jest.fn(),
    });
    (useIsAiMode as jest.Mock).mockReturnValue(false);
    mockUseRealPaging = false;
  });

  it('renders without crashing', async () => {
    render(<ExplorePageV1 {...mockProps} />);

    expect(await screen.findByText('ExploreV1')).toBeInTheDocument();
  });

  const lastExploreSearchResults = () =>
    (ExploreV1 as jest.Mock).mock.calls.at(-1)?.[0].searchResults;

  it("clears the previous query's rows when the next search fails", async () => {
    const results = {
      hits: { hits: [{ _id: '1' }], total: { value: 1 } },
      aggregations: {},
    };
    (searchQuery as jest.Mock)
      .mockResolvedValueOnce(results)
      .mockRejectedValueOnce(new Error('search failed'));
    const { rerender } = render(<ExplorePageV1 {...mockProps} />);
    await waitFor(() => expect(lastExploreSearchResults()).toBe(results));

    mockLocation.search = '?showDeleted=true';
    rerender(<ExplorePageV1 {...mockProps} />);

    await waitFor(() => expect(searchQuery).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(lastExploreSearchResults()).toBeUndefined());
  });

  it('does not replay an incomplete answer from the cache', async () => {
    const incomplete = {
      hits: { hits: [{ _id: '1' }], total: { value: 1 } },
      aggregations: {},
      isIncomplete: true,
    };
    (searchQuery as jest.Mock)
      .mockResolvedValueOnce(incomplete)
      .mockReturnValueOnce(new Promise(() => undefined));
    const { unmount } = render(<ExplorePageV1 {...mockProps} />);
    await waitFor(() => expect(lastExploreSearchResults()).toBe(incomplete));
    unmount();
    (ExploreV1 as jest.Mock).mockClear();

    render(<ExplorePageV1 {...mockProps} />);
    await waitFor(() => expect(searchQuery).toHaveBeenCalledTimes(2));

    expect(lastExploreSearchResults()).toBeUndefined();
  });

  it('keeps no-text tab links searching all assets', async () => {
    mockLocation.search = '';
    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    expect(searchQuery).toHaveBeenCalledWith(
      expect.objectContaining({ searchIndex: SearchIndex.DATA_ASSET })
    );
  });

  it('does not write a page size it cannot offer back to the shared URL', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    // 24 is the connections grid's size, in the shared param because app mode keeps this page
    // mounted behind that one. Correcting it from here overwrote the grid's selection.
    mockLocation.search = '?pageSize=24';
    mockUseRealPaging = true;

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    const wrotePageSize = mockNavigate.mock.calls.some(
      ([to]) => typeof to === 'object' && to?.search?.includes('pageSize=')
    );

    expect(wrotePageSize).toBe(false);
  });

  it('stretches the AI search header wrapper across the Explore page', async () => {
    (useIsAiMode as jest.Mock).mockReturnValue(true);

    render(<ExplorePageV1 {...mockProps} />);

    expect(
      (await screen.findByTestId('explore-search-card')).parentElement
    ).toHaveClass('tw:w-full');
  });

  it('calls navigate exactly once with quickFilter when filter changes', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);

    let capturedCallback:
      | ((filter?: Record<string, unknown>) => void)
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onChangeAdvancedSearchQuickFilters,
      }: {
        onChangeAdvancedSearchQuickFilters?: (
          filter?: Record<string, unknown>
        ) => void;
      }) => {
        capturedCallback = onChangeAdvancedSearchQuickFilters;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    const testFilter = {
      query: {
        bool: {
          must: [{ bool: { should: [{ term: { entityType: 'table' } }] } }],
        },
      },
    };

    act(() => {
      capturedCallback?.(testFilter);
    });

    expect(mockNavigate).toHaveBeenCalledTimes(1);
    expect(mockNavigate.mock.calls[0][0].search).toContain('quickFilter');
    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );
  });

  it.each([
    ['owner', 'ownerDisplayName', 'admin', SearchIndex.TOPIC, true],
    ['tag', 'tags.tagFQN', 'PII.Sensitive', SearchIndex.TOPIC, true],
    // The column index has no ownerDisplayName and the Columns tab offers no owner filter
    ['owner', 'ownerDisplayName', 'admin', SearchIndex.COLUMN, false],
  ])(
    'carries the %s quick filter to the %s tab: %s',
    async (_name, termKey, value, targetIndex, isCarried) => {
      const mockNavigate = jest.fn();
      (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
      mockLocation.search = `?quickFilter=${encodeURIComponent(
        JSON.stringify({
          query: {
            bool: {
              must: [{ bool: { should: [{ term: { [termKey]: value } }] } }],
            },
          },
        })
      )}`;

      let changeSearchIndex: ((searchIndex: SearchIndex) => void) | undefined;
      (ExploreV1 as jest.Mock).mockImplementation(
        ({
          onChangeSearchIndex,
        }: {
          onChangeSearchIndex: (searchIndex: SearchIndex) => void;
        }) => {
          changeSearchIndex = onChangeSearchIndex;

          return <p>ExploreV1</p>;
        }
      );

      render(<ExplorePageV1 {...mockProps} />);
      await screen.findByText('ExploreV1');

      act(() => {
        changeSearchIndex?.(targetIndex);
      });

      const search = decodeURIComponent(mockNavigate.mock.calls.at(-1)[0]);

      expect(search.includes(`"${termKey}":"${value}"`)).toBe(isCarried);
    }
  );

  it('navigates with a pathname built from the route tab, not the current router location, when a quick filter changes', async () => {
    // Regression guard for the bug this fix addresses: a stale/unrelated
    // router location must not leak into the pathname a filter-change
    // navigation targets.
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    (useCustomLocation as jest.Mock).mockReturnValue({
      pathname: '/context-center/overview',
      search: '',
    });

    let capturedCallback:
      | ((filter?: Record<string, unknown>) => void)
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onChangeAdvancedSearchQuickFilters,
      }: {
        onChangeAdvancedSearchQuickFilters?: (
          filter?: Record<string, unknown>
        ) => void;
      }) => {
        capturedCallback = onChangeAdvancedSearchQuickFilters;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    act(() => {
      capturedCallback?.({ query: { bool: { must: [] } } });
    });

    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );
    expect(mockNavigate.mock.calls[0][0].pathname).not.toEqual(
      '/context-center/overview'
    );
  });

  it('preserves currentPage and pageSize when quick filter changes', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    (useCustomLocation as jest.Mock).mockReturnValue({
      pathname: 'pathname',
      search: '?currentPage=3&pageSize=25&search=orders',
    });

    let capturedCallback:
      | ((filter?: Record<string, unknown>) => void)
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onChangeAdvancedSearchQuickFilters,
      }: {
        onChangeAdvancedSearchQuickFilters?: (
          filter?: Record<string, unknown>
        ) => void;
      }) => {
        capturedCallback = onChangeAdvancedSearchQuickFilters;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    act(() => {
      capturedCallback?.({
        query: {
          bool: {
            must: [{ bool: { should: [{ term: { entityType: 'table' } }] } }],
          },
        },
      });
    });

    const searchParams = new URLSearchParams(
      mockNavigate.mock.calls[0][0].search
    );

    expect(searchParams.get('currentPage')).toBe('3');
    expect(searchParams.get('pageSize')).toBe('25');
  });

  it('preserves currentPage and pageSize when browse filter changes', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    (useCustomLocation as jest.Mock).mockReturnValue({
      pathname: 'pathname',
      search: '?currentPage=3&pageSize=25',
    });

    let capturedCallback:
      | ((payload: {
          browseFields: ExploreQuickFilterField[];
          quickFilter?: Record<string, unknown>;
        }) => void)
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onTreeSelect,
      }: {
        onTreeSelect?: (payload: {
          browseFields: ExploreQuickFilterField[];
          quickFilter?: Record<string, unknown>;
        }) => void;
      }) => {
        capturedCallback = onTreeSelect;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    act(() => {
      capturedCallback?.({
        browseFields: [
          {
            key: 'serviceType',
            label: 'Service Type',
            value: [{ key: 'BigQuery', label: 'BigQuery' }],
          },
        ],
      });
    });

    const searchParams = new URLSearchParams(
      mockNavigate.mock.calls[0][0].search
    );

    expect(searchParams.get('currentPage')).toBe('3');
    expect(searchParams.get('pageSize')).toBe('25');
    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );
  });

  it('resets currentPage when show deleted changes', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    (useCustomLocation as jest.Mock).mockReturnValue({
      pathname: 'pathname',
      search: '?currentPage=3&pageSize=25',
    });

    let capturedCallback: ExploreProps['onChangeShowDeleted'] | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onChangeShowDeleted,
      }: {
        onChangeShowDeleted?: ExploreProps['onChangeShowDeleted'];
      }) => {
        capturedCallback = onChangeShowDeleted;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    act(() => {
      capturedCallback?.(true);
    });

    const searchParams = new URLSearchParams(
      mockNavigate.mock.calls[0][0].search
    );

    expect(searchParams.get('currentPage')).toBe('1');
    expect(searchParams.get('pageSize')).toBe('25');
    expect(searchParams.get('showDeleted')).toBe('true');
    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );
  });

  it('writes the custom property filter to the URL and drops it when cleared', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);
    (useCustomLocation as jest.Mock).mockReturnValue({
      pathname: 'pathname',
      search: '?currentPage=3&pageSize=25',
    });

    let capturedCallback:
      | ExploreProps['onChangeCustomPropertyFilter']
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementation(
      ({
        onChangeCustomPropertyFilter,
      }: {
        onChangeCustomPropertyFilter?: ExploreProps['onChangeCustomPropertyFilter'];
      }) => {
        capturedCallback = onChangeCustomPropertyFilter;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    const filter = JSON.stringify({ query: { term: { entityType: 'table' } } });

    act(() => {
      capturedCallback?.(filter);
    });

    const applied = new URLSearchParams(mockNavigate.mock.calls[0][0].search);

    expect(applied.get('customPropertyFilter')).toBe(filter);
    expect(applied.get('currentPage')).toBe('1');
    expect(applied.get('pageSize')).toBe('25');
    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );

    act(() => {
      capturedCallback?.('');
    });

    const cleared = new URLSearchParams(mockNavigate.mock.calls[1][0].search);

    expect(cleared.has('customPropertyFilter')).toBe(false);
  });

  it('navigates once with both sort field and order when the sort changes', async () => {
    const mockNavigate = jest.fn();
    (useNavigate as jest.Mock).mockReturnValue(mockNavigate);

    let capturedCallback:
      | ((sortVal: string, sortOrderVal: string) => void)
      | undefined;
    (ExploreV1 as jest.Mock).mockImplementationOnce(
      ({
        onChangeSort,
      }: {
        onChangeSort?: (sortVal: string, sortOrderVal: string) => void;
      }) => {
        capturedCallback = onChangeSort;

        return <p>ExploreV1</p>;
      }
    );

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    act(() => {
      capturedCallback?.('name.keyword', 'asc');
    });

    expect(mockNavigate).toHaveBeenCalledTimes(1);
    expect(mockNavigate.mock.calls[0][0].pathname).toEqual(
      getExploreTabPath('tables')
    );

    const searchParams = new URLSearchParams(
      mockNavigate.mock.calls[0][0].search
    );

    expect(searchParams.get('sort')).toBe('name.keyword');
    expect(searchParams.get('sortOrder')).toBe('asc');
    expect(searchParams.get('currentPage')).toBe('1');
  });

  it('drops a sort order the selected field does not offer before searching', async () => {
    // A header search keeps sortOrder=asc from a previous "A to Z" pick while resetting the
    // field to relevance, which only offers best-match-first (desc).
    mockLocation.search = '?search=orders&sort=_score&sortOrder=asc';

    render(<ExplorePageV1 {...mockProps} />);
    await screen.findByText('ExploreV1');

    expect(ExploreV1).toHaveBeenLastCalledWith(
      expect.objectContaining({ sortValue: '_score', sortOrder: 'desc' }),
      expect.anything()
    );

    await waitFor(() =>
      expect(searchQuery).toHaveBeenCalledWith(
        expect.objectContaining({ sortField: '_score', sortOrder: 'desc' })
      )
    );

    expect(searchQuery).not.toHaveBeenCalledWith(
      expect.objectContaining({ sortOrder: 'asc' })
    );
  });

  describe('search count revalidation', () => {
    const resultsResponse = {
      hits: { hits: [], total: { value: 42 } },
      aggregations: {},
    };

    afterEach(() => {
      jest.restoreAllMocks();
    });

    const renderCustomerSearch = async () => {
      (searchEntityTypeCounts as jest.Mock).mockResolvedValueOnce({
        aggregations: {
          entityType: {
            buckets: [
              { key: 'table', doc_count: 42 },
              { key: 'dashboard', doc_count: 18 },
            ],
          },
        },
        hits: { hits: [], total: { value: 60 } },
      });
      (searchQuery as jest.Mock).mockResolvedValueOnce(resultsResponse);
      (ExploreV1 as jest.Mock).mockImplementation(
        ({ tabItems }: ExploreProps) => (
          <>
            {tabItems.map(({ key, count }) => (
              <p key={key}>{`${key}: ${count}`}</p>
            ))}
          </>
        )
      );
      mockLocation.search = '?search=customer';
      const view = render(<ExplorePageV1 {...mockProps} />);
      await act(async () => undefined);

      expect(
        screen.getByText(`${SearchIndex.DASHBOARD}: 18`)
      ).toBeInTheDocument();

      return view;
    };

    // The next count request stays pending until the returned callback fails it; the next
    // results request reports 41 tables.
    const holdNextCountRequest = () => {
      let rejectCounts: (error: Error) => void = (_error) => undefined;
      (searchEntityTypeCounts as jest.Mock).mockImplementationOnce(
        () =>
          new Promise((_resolve, reject) => {
            rejectCounts = reject;
          })
      );
      (searchQuery as jest.Mock).mockResolvedValueOnce({
        ...resultsResponse,
        hits: { hits: [], total: { value: 41 } },
      });

      return () => rejectCounts(new Error('Count unavailable'));
    };

    const getCachedData = () =>
      Array.from(
        useExploreCache.getState().entries.values(),
        ({ data }) => data
      );

    it.each([true, false])(
      'preserves other tab badges and cached counts after a count failure (cache hit: %s)',
      async (cacheHit) => {
        const view = await renderCustomerSearch();
        // The per-tab results remain fresh after the shared count cache expires.
        jest.spyOn(Date, 'now').mockReturnValue(Date.now() + 2001);
        const failCounts = holdNextCountRequest();

        await act(async () => {
          if (cacheHit) {
            view.unmount();
            render(<ExplorePageV1 {...mockProps} />);
          } else {
            // A new sort order misses the page cache but changes no tab's count.
            mockLocation.search = '?search=customer&sortOrder=asc';
            view.rerender(<ExplorePageV1 {...mockProps} />);
          }
        });

        expect(
          screen.getByText(`${SearchIndex.TABLE}: 41`)
        ).toBeInTheDocument();
        expect(
          screen.getByText(`${SearchIndex.DASHBOARD}: 18`)
        ).toBeInTheDocument();

        await act(async () => {
          failCounts();
        });

        expect(
          screen.getByText(`${SearchIndex.DASHBOARD}: 18`)
        ).toBeInTheDocument();
        expect(getCachedData()).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              hitCounts: {
                [SearchIndex.TABLE]: 41,
                [SearchIndex.DASHBOARD]: 18,
              },
            }),
          ])
        );
      }
    );

    it.each([
      ['query text', '?search=orders'],
      [
        'quick filter',
        `?search=customer&quickFilter=${encodeURIComponent(
          JSON.stringify({
            query: {
              bool: {
                must: [
                  {
                    bool: {
                      should: [{ term: { 'owners.displayName.keyword': 'a' } }],
                    },
                  },
                ],
              },
            },
          })
        )}`,
      ],
      ['deleted flag', '?search=customer&showDeleted=true'],
    ])(
      'does not carry other tab badges into a search with a new %s when counts fail',
      async (_change, search) => {
        const view = await renderCustomerSearch();
        const failCounts = holdNextCountRequest();

        await act(async () => {
          mockLocation.search = search;
          view.rerender(<ExplorePageV1 {...mockProps} />);
        });

        expect(
          screen.getByText(`${SearchIndex.TABLE}: 41`)
        ).toBeInTheDocument();
        expect(
          screen.queryByText(`${SearchIndex.DASHBOARD}: 18`)
        ).not.toBeInTheDocument();

        await act(async () => {
          failCounts();
        });

        expect(
          screen.queryByText(`${SearchIndex.DASHBOARD}: 18`)
        ).not.toBeInTheDocument();
        expect(getCachedData()).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              hitCounts: { [SearchIndex.TABLE]: 41 },
            }),
          ])
        );
      }
    );
  });
});
