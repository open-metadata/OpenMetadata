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
import type { JsonTree } from '@react-awesome-query-builder/ui';
import { Utils as QbUtils } from '@react-awesome-query-builder/ui';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { getCustomPropertySubfields } from '../../../test/unit/queryBuilderHarness';
import advancedSearchClassBase from '../../../utils/AdvancedSearchClassBase';
import jsonLogicSearchClassBase from '../../../utils/JSONLogicSearchClassBase';
import { buildQueryBuilderConfig } from '../../../utils/queryBuilder/config';
import { formatQuery } from '../../../utils/queryBuilder/formatters';
import { SearchOutputType } from '../../Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import QueryBuilder from './QueryBuilder';
import { CUSTOM_PROPERTY_FILTER_BUTTON_PRESET } from './QueryBuilderCanvas/QueryBuilderCanvas.constants';

// setupTests.js globally stubs `advancedSearchClassBase.getQbConfigs` to `{}`.
// This suite renders a real builder, so it needs the real config.
jest.mock('../../../utils/AdvancedSearchClassBase', () =>
  jest.requireActual('../../../utils/AdvancedSearchClassBase')
);

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../../utils/RouterUtils', () => ({
  getExplorePath: jest.fn(),
}));

// `Add group` opens a react-aria menu, which cannot be opened under jsdom.
// Standing in for it keeps these tests about the canvas: the stub exposes the
// same testid plus one button per conjunction, so a test can add a group and
// say which conjunction joins it.
jest.mock('./QueryBuilderCanvas/QueryBuilderAddGroup', () => ({
  __esModule: true,
  default: ({
    conjunctions,
    testId,
    onAdd,
  }: {
    conjunctions: string[];
    testId: string;
    onAdd: (conjunction?: string) => void;
  }) => (
    <div data-testid={testId}>
      {conjunctions.map((conjunction) => (
        <button
          data-testid={`${testId}-${conjunction.toLowerCase()}`}
          key={conjunction}
          type="button"
          onClick={() => onAdd(conjunction)}>
          {conjunction}
        </button>
      ))}
    </div>
  ),
}));

const COUNT_DEBOUNCE_WINDOW = 1000;

const { searchQuery } = jest.requireMock('../../../rest/searchAPI');
const { getExplorePath } = jest.requireMock('../../../utils/RouterUtils');

// jest.config sets `clearMocks: true`, which strips implementations declared in
// a module factory after the first test that runs. Re-arm them each time.
beforeEach(() => {
  searchQuery.mockResolvedValue({ hits: { total: { value: 42 } } });
  getExplorePath.mockReturnValue('/explore?');
});

const renderBuilder = (props = {}) =>
  render(
    <QueryBuilder
      entityType={EntityType.TABLE}
      outputType={SearchOutputType.ElasticSearch}
      {...props}
    />
  );

/** Adds a peer group, saying which conjunction joins it. */
const addGroup = (conjunction = 'AND') =>
  fireEvent.click(
    screen.getByTestId(`advanced-search-add-group-${conjunction.toLowerCase()}`)
  );

/**
 * The conjunction the visible control governs: the innermost group that
 * actually holds rules, skipping any wrapper group RAQB seeded around it.
 */
const conjunctionOfRuleHolder = (tree?: JsonTree) => {
  let node = tree as JsonTree | undefined;

  while (
    node?.children1?.length === 1 &&
    (node.children1 as JsonTree[])[0]?.children1
  ) {
    node = (node.children1 as JsonTree[])[0];
  }

  return (node?.properties as { conjunction?: string } | undefined)
    ?.conjunction;
};

describe('QueryBuilder', () => {
  it('should render the builder', () => {
    renderBuilder();

    expect(screen.getByTestId('query-builder-form-field')).toBeInTheDocument();
  });

  describe('groupMode', () => {
    it('should not offer an add-group affordance in flat mode', () => {
      renderBuilder({ groupMode: 'flat' });

      expect(
        screen.queryByTestId('advanced-search-add-group')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('add-group-condition-button')
      ).not.toBeInTheDocument();
    });

    it('should offer an add-group affordance in nested mode', () => {
      renderBuilder({ groupMode: 'nested' });

      expect(
        screen.getAllByTestId('advanced-search-add-group').length
      ).toBeGreaterThan(0);
    });

    it('should still render a JSONLogic rule_group in flat mode', () => {
      // The seeded JSONLogic tree is group -> rule_group(some) -> rule. If
      // flat mode were implemented as a depth cap this would render nothing.
      renderBuilder({
        groupMode: 'flat',
        outputType: SearchOutputType.JSONLogic,
      });

      // The rule_group renders as the outermost card — RAQB's wrapper group
      // around it is chrome, so it is not drawn — and the field it groups on
      // is edited in the row's Field column, so the card shows exactly one.
      expect(screen.getAllByTestId('query-builder-group-card')).toHaveLength(1);
      expect(
        screen.getAllByTestId('advanced-search-field-select')
      ).toHaveLength(1);
    });
  });

  describe('delete affordances', () => {
    it('should hide the delete button while a single rule remains', () => {
      renderBuilder({ groupMode: 'flat' });

      expect(
        screen.queryByTestId('delete-condition-button')
      ).not.toBeInTheDocument();
    });

    it('should show the delete button on a single rule when the caller allows removing the last rule', () => {
      renderBuilder({ groupMode: 'flat', allowRemoveLastRule: true });

      expect(screen.getByTestId('delete-condition-button')).toBeInTheDocument();
    });

    // The caller resets its screen on an emptied tree, so mounting must never emit one, and deleting the last rule
    // must emit one rather than re-seed a blank rule.
    it('should emit a tree with no rules once the last rule is removed', async () => {
      const onChange = jest.fn();
      const ruleCount = (tree?: JsonTree): number =>
        tree?.children1
          ? (tree.children1 as JsonTree[]).reduce(
              (total, child) => total + ruleCount(child),
              0
            )
          : 1;

      renderBuilder({ groupMode: 'flat', allowRemoveLastRule: true, onChange });

      expect(
        onChange.mock.calls.some(([, tree]) => ruleCount(tree) === 0)
      ).toBe(false);

      await act(async () => {
        fireEvent.click(screen.getByTestId('delete-condition-button'));
      });

      await waitFor(() =>
        expect(ruleCount(onChange.mock.calls.at(-1)?.[1])).toBe(0)
      );

      expect(
        screen.queryByTestId('delete-condition-button')
      ).not.toBeInTheDocument();
    });

    it('should show delete buttons once a second rule is added', async () => {
      renderBuilder({ groupMode: 'flat' });

      fireEvent.click(screen.getByTestId('add-condition-button'));

      await waitFor(() =>
        expect(
          screen.getAllByTestId('delete-condition-button').length
        ).toBeGreaterThan(0)
      );
    });
  });

  describe('readonly', () => {
    it('should offer neither add nor delete', () => {
      renderBuilder({ groupMode: 'flat', readonly: true });

      expect(
        screen.queryByTestId('add-condition-button')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('delete-condition-button')
      ).not.toBeInTheDocument();
    });
  });

  describe('outputs', () => {
    it('should hand the caller the actions so it can drive add from its own chrome', () => {
      const onActionsReady = jest.fn();
      renderBuilder({ onActionsReady });

      expect(onActionsReady).toHaveBeenCalled();
      expect(typeof onActionsReady.mock.calls[0][0].addRule).toBe('function');
    });

    it('should report an unfinished rule as invalid', async () => {
      const onValidityChange = jest.fn();
      renderBuilder({ groupMode: 'flat', onValidityChange });

      fireEvent.click(screen.getByTestId('add-condition-button'));

      await waitFor(() => expect(onValidityChange).toHaveBeenCalled());

      expect(onValidityChange).toHaveBeenLastCalledWith(false);
    });

    it('should emit a value, a tree and meta on change', async () => {
      const onChange = jest.fn();
      renderBuilder({ groupMode: 'flat', onChange });

      fireEvent.click(screen.getByTestId('add-condition-button'));

      await waitFor(() => expect(onChange).toHaveBeenCalled());

      const [, tree, meta] = onChange.mock.calls.at(-1) ?? [];

      expect(tree).toBeDefined();
      expect(meta?.outputType).toBe(SearchOutputType.ElasticSearch);
    });
  });

  describe('count preview', () => {
    it('should not issue a search when the preview is disabled', async () => {
      renderBuilder({ groupMode: 'flat', showCountPreview: false });

      fireEvent.click(screen.getByTestId('add-condition-button'));

      expect(searchQuery).not.toHaveBeenCalled();
    });
  });

  // These are the handles Playwright addresses the builder through. Before
  // they existed the specs had to reach into RAQB's own DOM — `.rule`,
  // `.rule--field`, `.rule--operator`, `.rule--widget--TEXT`, `.widget--widget`
  // — none of which the canvas renders any more
  // — which is a bet on a third-party library's internals. Asserting them here
  // means a rename cannot pass CI silently.
  describe('Playwright test handles', () => {
    it('should expose the builder root', () => {
      renderBuilder({ groupMode: 'flat' });

      expect(
        screen.getByTestId('query-builder-form-field')
      ).toBeInTheDocument();
    });

    it('should expose the field and operator selects separately', () => {
      renderBuilder({ groupMode: 'flat' });

      expect(
        screen.getAllByTestId('advanced-search-field-select').length
      ).toBeGreaterThan(0);
      expect(
        screen.getAllByTestId('advanced-search-operator-select').length
      ).toBeGreaterThan(0);
    });

    it('should expose the conjunction control and its options once a group has two rules', async () => {
      renderBuilder({ groupMode: 'nested' });

      fireEvent.click(screen.getAllByTestId('advanced-search-add-rule')[0]);

      await waitFor(() =>
        expect(
          screen.getAllByTestId('advanced-search-conjunction').length
        ).toBeGreaterThan(0)
      );

      expect(
        screen.getAllByTestId('advanced-search-conjunction-and').length
      ).toBeGreaterThan(0);
      expect(
        screen.getAllByTestId('advanced-search-conjunction-or').length
      ).toBeGreaterThan(0);
    });

    it.each(['nested', 'flat'])(
      'should emit the new conjunction when the control is switched (%s)',
      async (groupMode) => {
        const onChange = jest.fn();
        renderBuilder({ groupMode, onChange });

        const addTestId =
          groupMode === 'nested'
            ? 'advanced-search-add-rule'
            : 'add-condition-button';
        fireEvent.click(screen.getAllByTestId(addTestId)[0]);

        await waitFor(() =>
          expect(
            screen.getAllByTestId('advanced-search-conjunction-or').length
          ).toBeGreaterThan(0)
        );

        onChange.mockClear();
        fireEvent.click(
          screen.getAllByTestId('advanced-search-conjunction-or')[0]
        );

        await waitFor(() => expect(onChange).toHaveBeenCalled());

        const emittedTree = onChange.mock.calls.at(-1)?.[1];

        // The control belongs to the group that holds the rules. In nested
        // mode RAQB wraps that group in one more, and the wrapper is not
        // drawn, so the conjunction lands one level in.
        expect(conjunctionOfRuleHolder(emittedTree)).toBe('OR');
      }
    );

    // RAQB's addGroup only seeds a rule when `shouldCreateEmptyGroup` is
    // falsy. Forcing it true produced a group with nothing in it — a box the
    // user could see but not filter with.
    it('should put a usable rule inside a newly added group', async () => {
      renderBuilder({ groupMode: 'nested' });

      const rulesBefore = screen.getAllByTestId(
        'advanced-search-field-select'
      ).length;
      const cardsBefore = screen.getAllByTestId(
        'query-builder-group-card'
      ).length;
      addGroup();

      await waitFor(() =>
        expect(
          screen.getAllByTestId('query-builder-group-card').length
        ).toBeGreaterThan(cardsBefore)
      );

      // The new group must bring its own rule, not arrive empty.
      expect(
        screen.getAllByTestId('advanced-search-field-select').length
      ).toBeGreaterThan(rulesBefore);
    });

    it('should expose the add and delete affordances by testid in nested mode', () => {
      renderBuilder({ groupMode: 'nested' });

      expect(
        screen.getAllByTestId('advanced-search-add-rule').length
      ).toBeGreaterThan(0);
      expect(
        screen.getAllByTestId('advanced-search-add-group').length
      ).toBeGreaterThan(0);
    });
  });

  describe('JSONLogic chrome', () => {
    it('should render the label above the builder', () => {
      renderBuilder({
        outputType: SearchOutputType.JSONLogic,
        label: 'Semantic rule',
      });

      expect(screen.getByText('Semantic rule')).toBeInTheDocument();
    });

    it('should not render a count banner', async () => {
      renderBuilder({ outputType: SearchOutputType.JSONLogic });

      await waitFor(() =>
        expect(
          screen.queryByTestId('view-assets-banner-count')
        ).not.toBeInTheDocument()
      );
    });
  });
});

describe('QueryBuilder – with a complete rule', () => {
  const completeTree = (value: string) =>
    ({
      id: 'root',
      type: 'group',
      properties: { conjunction: 'AND', not: false },
      children1: {
        r1: {
          type: 'rule',
          id: 'r1',
          properties: {
            field: 'description',
            operator: 'match_phrase',
            value: [value],
            valueSrc: ['value'],
          },
        },
      },
    } as never);

  it('should count matches and build an explore link', async () => {
    render(
      <QueryBuilder
        showCountPreview
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        tree={completeTree('sales')}
      />
    );

    fireEvent.click(screen.getAllByTestId('add-condition-button')[0]);

    await waitFor(() => expect(searchQuery).toHaveBeenCalled(), {
      timeout: 3000,
    });

    expect(getExplorePath).toHaveBeenCalled();
  });

  // The count is scoped to the builder's entity type, in place; the link's Advanced Search has to carry the builder's
  // own rules, with the scope applied as the quick filter instead.
  it("should link Explore with the builder's own filter, scoped only in the quick filter", async () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        showCountPreview={false}
        tree={completeTree('sales')}
      />
    );

    fireEvent.click(screen.getAllByTestId('add-condition-button')[0]);
    await waitFor(() => expect(getExplorePath).toHaveBeenCalled());

    const { extraParameters } = getExplorePath.mock.calls.at(-1)[0];

    expect(extraParameters.queryFilter).toContain('sales');
    expect(extraParameters.queryFilter).not.toContain('entityType.keyword');
    expect(extraParameters.quickFilter).toContain('entityType.keyword');
  });

  it('should not count when the preview is switched off', async () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        showCountPreview={false}
        tree={completeTree('sales')}
      />
    );

    fireEvent.click(screen.getAllByTestId('add-condition-button')[0]);
    await waitFor(() => expect(getExplorePath).toHaveBeenCalled());

    expect(searchQuery).not.toHaveBeenCalled();
  });

  it('should reload when the caller replaces the tree', async () => {
    const { rerender } = render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        tree={completeTree('sales')}
      />
    );

    rerender(
      <QueryBuilder
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        tree={completeTree('marketing')}
      />
    );

    await waitFor(() =>
      expect(screen.getByTestId('query-builder-form-field')).toBeInTheDocument()
    );
  });
});

describe('QueryBuilder – defaults', () => {
  it('should render with no output type or entity type given', () => {
    render(<QueryBuilder />);

    // Elasticsearch output in flat mode: one card, and no "add group".
    expect(screen.getByTestId('query-builder-form-field')).toBeInTheDocument();
    expect(screen.getAllByTestId('query-builder-group-card')).toHaveLength(1);
    expect(
      screen.queryByTestId('advanced-search-add-group')
    ).not.toBeInTheDocument();
  });

  it('should withhold the explore link when the caller opts out', async () => {
    render(
      <QueryBuilder
        showCountPreview
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        showExploreLink={false}
        tree={
          {
            id: 'root',
            type: 'group',
            properties: { conjunction: 'AND', not: false },
            children1: {
              r1: {
                type: 'rule',
                id: 'r1',
                properties: {
                  field: 'description',
                  operator: 'match_phrase',
                  value: ['sales'],
                  valueSrc: ['value'],
                },
              },
            },
          } as never
        }
      />
    );

    fireEvent.click(screen.getAllByTestId('add-condition-button')[0]);

    await waitFor(() => expect(searchQuery).toHaveBeenCalled(), {
      timeout: 3000,
    });

    expect(
      screen.queryByTestId('view-assets-banner-button')
    ).not.toBeInTheDocument();
  });
});

// Serialises to a `nested` query over `customPropertiesTyped`, the one shape
// the filter could write but not read back.
describe('QueryBuilder – a saved custom-property filter', () => {
  const fields = {
    ...(advancedSearchClassBase.getQbConfigs([SearchIndex.TABLE] as never, {})
      .fields as object),
    extension: {
      label: 'label.custom-property-plural',
      type: '!group',
      subfields: {
        'strCP.keyword': {
          type: 'text',
          label: 'strCP',
          operators: ['equal', 'not_equal', 'like', 'not_like'],
          valueSources: ['value'],
        },
      },
    },
  } as never;

  const savedFilter = JSON.stringify({
    query: {
      bool: {
        must: [
          {
            bool: {
              must: [
                {
                  nested: {
                    path: 'customPropertiesTyped',
                    ignore_unmapped: true,
                    query: {
                      bool: {
                        must: [
                          { term: { 'customPropertiesTyped.name': 'strCP' } },
                          {
                            term: {
                              'customPropertiesTyped.stringValue': 'anuj',
                            },
                          },
                        ],
                      },
                    },
                  },
                },
                { term: { entityType: 'table' } },
              ],
            },
          },
        ],
      },
    },
  });

  it('should reload it into the same controls the user built it with', () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        fields={fields}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        value={savedFilter}
        onChange={jest.fn()}
      />
    );

    expect(
      Array.from(document.querySelectorAll('input')).map((input) => input.value)
    ).toEqual(['label.custom-property-plural', 'strCP', 'label.is', 'anuj']);
  });
});

// `extension` is a `!struct` here and a `!group` in Elasticsearch; both must
// render the same drill without changing the rule JSONLogic stores.
describe('QueryBuilder – a custom property in a JSONLogic builder', () => {
  const fields = {
    ...(jsonLogicSearchClassBase.getQbConfigs([SearchIndex.TABLE] as never, {})
      .fields as object),
    extension: {
      label: 'label.custom-property-plural',
      type: '!struct',
      subfields: {
        'otherCP.keyword': {
          type: 'text',
          label: 'otherCP',
          operators: ['equal', 'not_equal'],
          valueSources: ['value'],
        },
        'strCP.keyword': {
          type: 'text',
          label: 'strCP',
          operators: ['equal', 'not_equal'],
          valueSources: ['value'],
        },
      },
    },
  } as never;

  const savedRule =
    '{"and":[{"==":[{"var":"extension.strCP.keyword"},"anuj"]}]}';

  it('should offer the property in two steps, as the Elasticsearch builders do', () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        fields={fields}
        groupMode="flat"
        outputType={SearchOutputType.JSONLogic}
        value={savedRule}
        onChange={jest.fn()}
      />
    );

    expect(screen.getAllByTestId(/advanced-search-field-select/)).toHaveLength(
      2
    );
    expect(
      Array.from(document.querySelectorAll('input')).map((input) => input.value)
    ).toEqual(['label.custom-property-plural', 'strCP', 'label.is', 'anuj']);
  });

  it('should keep both levels on the row that deletes them', () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        fields={fields}
        groupMode="flat"
        outputType={SearchOutputType.JSONLogic}
        value={savedRule}
        onChange={jest.fn()}
      />
    );

    // The button aligns to the row's first line rather than its last, so a row
    // that wraps cannot drag it away from the rule it removes.
    expect(screen.getByTestId('query-builder-rule-0')).toHaveClass(
      'tw:items-start'
    );
  });

  it('should store the rule exactly as it did before', () => {
    const config = buildQueryBuilderConfig({
      outputType: SearchOutputType.JSONLogic,
      searchIndex: SearchIndex.TABLE,
      entityType: EntityType.TABLE,
      groupMode: 'flat',
      fields,
    });

    const tree = QbUtils.checkTree(
      QbUtils.loadTree({
        id: 'aaaaaaaa-1111-4111-8111-111111111111',
        type: 'group',
        properties: { conjunction: 'AND', not: false },
        children1: {
          'cccccccc-3333-4333-8333-333333333333': {
            type: 'rule',
            properties: {
              field: 'extension.strCP.keyword',
              operator: 'equal',
              value: ['anuj'],
              valueSrc: ['value'],
            },
          },
        },
      } as never),
      config
    );

    expect(formatQuery(tree, config, SearchOutputType.JSONLogic).value).toBe(
      savedRule
    );
  });
});

// Asked about with `some` over its rows, so the row carries three levels.
describe('QueryBuilder – a table custom property', () => {
  const column = {
    operators: ['equal', 'not_equal'],
    type: 'text',
    valueSources: ['value'],
  };

  const fields = {
    ...(jsonLogicSearchClassBase.getQbConfigs([SearchIndex.TABLE] as never, {})
      .fields as object),
    extension: {
      label: 'label.custom-property-plural',
      type: '!struct',
      subfields: {
        'testCPTable.rows': {
          label: 'testCPTable',
          mode: 'some',
          subfields: {
            id: { ...column, label: 'id' },
            name: { ...column, label: 'name' },
          },
          type: '!group',
        },
      },
    },
  } as never;

  it('should name every level and keep them on the row that deletes them', () => {
    render(
      <QueryBuilder
        entityType={EntityType.TABLE}
        fields={fields}
        groupMode="flat"
        outputType={SearchOutputType.JSONLogic}
        value='{"and":[{"some":[{"var":"extension.testCPTable.rows"},{"==":[{"var":"name"},"karan"]}]}]}'
        onChange={jest.fn()}
      />
    );

    expect(screen.getAllByTestId(/advanced-search-field-select/)).toHaveLength(
      3
    );
    expect(
      Array.from(document.querySelectorAll('input')).map((input) => input.value)
    ).toEqual([
      'label.custom-property-plural',
      'testCPTable',
      'name',
      'label.is',
      'karan',
    ]);
  });
});

describe('QueryBuilder – a count left over from a cleared filter', () => {
  const completeTree = {
    id: 'root',
    type: 'group',
    properties: { conjunction: 'AND', not: false },
    children1: {
      r1: {
        type: 'rule',
        id: 'r1',
        properties: {
          field: 'description',
          operator: 'match_phrase',
          value: ['sales'],
          valueSrc: ['value'],
        },
      },
    },
  } as never;

  const renderWithCount = () =>
    render(
      <QueryBuilder
        showCountPreview
        entityType={EntityType.TABLE}
        groupMode="flat"
        outputType={SearchOutputType.ElasticSearch}
        tree={completeTree}
      />
    );

  const countBanner = () =>
    screen.queryByTestId('view-assets-banner-count') ??
    screen.queryByTestId('view-assets-banner-button');

  beforeEach(() => jest.useFakeTimers());

  afterEach(() => jest.useRealTimers());

  it('should not run a count the user scheduled and then cleared', async () => {
    renderWithCount();

    fireEvent.click(screen.getAllByTestId('add-condition-button')[0]);
    fireEvent.click(screen.getAllByTestId('delete-condition-button')[0]);

    await act(async () => {
      jest.advanceTimersByTime(COUNT_DEBOUNCE_WINDOW);
    });

    expect(searchQuery).not.toHaveBeenCalled();
    expect(countBanner()).toBeNull();
  });

  describe('rootField', () => {
    const fields = {
      extension: {
        label: 'Custom Properties',
        type: '!group',
        subfields: getCustomPropertySubfields(false),
      },
    } as never;
    const customPropertyRule = {
      bool: {
        must: [
          {
            nested: {
              path: 'customPropertiesTyped',
              ignore_unmapped: true,
              query: {
                bool: {
                  must: [
                    { term: { 'customPropertiesTyped.name': 'strCP' } },
                    { term: { 'customPropertiesTyped.stringValue': 'x' } },
                  ],
                },
              },
            },
          },
          { term: { entityType: 'table' } },
        ],
      },
    };
    // What the flat builder writes for one Table rule: its group, the drill level, then the scoped rule.
    const tableStringFilter = JSON.stringify({
      query: { bool: { must: [{ bool: { must: [customPropertyRule] } }] } },
    });

    it('should start a new rule inside the root field and hide its control', async () => {
      const onChange = jest.fn();
      renderBuilder({
        entityType: EntityType.ALL,
        fields,
        rootField: 'extension',
        onChange,
      });

      await waitFor(() =>
        expect(onChange).toHaveBeenLastCalledWith(
          '',
          expect.objectContaining({
            children1: [
              expect.objectContaining({
                type: 'rule_group',
                properties: expect.objectContaining({ field: 'extension' }),
              }),
            ],
          }),
          expect.anything()
        )
      );

      // The only Field control left is the entity type the root field groups by.
      expect(
        screen.getAllByTestId('advanced-search-field-select')
      ).toHaveLength(1);
      expect(screen.queryByDisplayValue('Custom Properties')).toBeNull();
    });

    it('should load a saved filter as entity type and property controls only', () => {
      renderBuilder({
        entityType: EntityType.ALL,
        fields,
        rootField: 'extension',
        value: tableStringFilter,
      });

      expect(screen.getByDisplayValue('Table')).toBeInTheDocument();
      expect(screen.getByDisplayValue('strCP')).toBeInTheDocument();
      expect(screen.queryByDisplayValue('Custom Properties')).toBeNull();
    });

    describe('row layout with two conditions', () => {
      const twoTableRules = JSON.stringify({
        query: {
          bool: {
            must: [
              { bool: { must: [customPropertyRule, customPropertyRule] } },
            ],
          },
        },
      });

      it('keeps each row on one line of equal columns on the bare surface', () => {
        renderBuilder({
          entityType: EntityType.ALL,
          fields,
          rootField: 'extension',
          surface: 'bare',
          value: twoTableRules,
        });

        const grids = screen.getAllByTestId('query-builder-rule-grid');

        expect(grids).toHaveLength(2);

        grids.forEach((grid) => {
          expect(grid).toHaveClass('tw:grid-flow-col', 'tw:auto-cols-fr');
          expect(grid.style.gridTemplateColumns).toBe('');
        });

        expect(screen.getAllByTestId('delete-condition-button')).toHaveLength(
          2
        );
      });

      it('keeps the wrapping auto-fit columns on a card surface', () => {
        renderBuilder({
          entityType: EntityType.ALL,
          fields,
          rootField: 'extension',
          value: twoTableRules,
        });

        expect(
          screen.getAllByTestId('query-builder-rule-grid')[0].style
            .gridTemplateColumns
        ).toContain('auto-fit');
      });
    });

    it('should keep the root field control when no rootField is set', () => {
      renderBuilder({
        entityType: EntityType.ALL,
        fields,
        value: tableStringFilter,
      });

      expect(screen.getByDisplayValue('Custom Properties')).toBeInTheDocument();
    });

    it('names each custom property level: Criteria, Asset Type, Custom Property', () => {
      renderBuilder({
        entityType: EntityType.ALL,
        fields,
        value: tableStringFilter,
      });

      const grid = screen.getByTestId('query-builder-rule-grid');

      expect(within(grid).getByText('label.criteria')).toBeInTheDocument();
      expect(within(grid).getByText('label.asset-type')).toBeInTheDocument();
      expect(
        within(grid).getByText('label.custom-property')
      ).toBeInTheDocument();
      // The accessible name matches the visible label, so no combobox falls back to "Field".
      expect(
        within(grid).getByRole('combobox', { name: 'label.criteria' })
      ).toBeInTheDocument();
      expect(
        within(grid).getByRole('combobox', { name: 'label.asset-type' })
      ).toBeInTheDocument();
      expect(
        within(grid).getByRole('combobox', { name: 'label.custom-property' })
      ).toBeInTheDocument();
      expect(
        within(grid).queryByRole('combobox', { name: 'label.field' })
      ).toBeNull();
    });

    it('drops the Criteria label with the hidden root level', () => {
      renderBuilder({
        entityType: EntityType.ALL,
        fields,
        rootField: 'extension',
        value: tableStringFilter,
      });

      const grid = screen.getByTestId('query-builder-rule-grid');

      expect(within(grid).queryByText('label.criteria')).toBeNull();
      expect(within(grid).getByText('label.asset-type')).toBeInTheDocument();
      expect(
        within(grid).getByText('label.custom-property')
      ).toBeInTheDocument();
    });
  });

  describe('bare surface', () => {
    it('draws no card', () => {
      renderBuilder({ groupMode: 'flat', surface: 'bare' });

      expect(screen.getByTestId('query-builder-group-card')).not.toHaveClass(
        'tw:border',
        'tw:bg-secondary'
      );
    });
  });

  describe('AND/OR size', () => {
    it('uses the size the button preset passes', () => {
      renderBuilder({
        groupMode: 'flat',
        buttonPreset: CUSTOM_PROPERTY_FILTER_BUTTON_PRESET,
      });

      expect(screen.getByTestId('advanced-search-conjunction-and')).toHaveClass(
        'tw:text-xs'
      );
    });

    it('keeps the regular size when the preset passes none, on any surface', () => {
      renderBuilder({ groupMode: 'flat', surface: 'bare' });

      expect(
        screen.getByTestId('advanced-search-conjunction-and')
      ).not.toHaveClass('tw:text-xs');
    });
  });
});
