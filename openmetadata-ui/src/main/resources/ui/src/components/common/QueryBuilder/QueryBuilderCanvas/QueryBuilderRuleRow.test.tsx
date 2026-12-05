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
import type {
  Actions,
  Config,
  FieldProps,
} from '@react-awesome-query-builder/ui';
import { fireEvent, render, screen } from '@testing-library/react';
import { QUERY_BUILDER_SURFACE } from '../../../../utils/queryBuilder/types';
import { EXPLORE_BUTTON_PRESET } from './QueryBuilderCanvas.constants';
import QueryBuilderRuleRow from './QueryBuilderRuleRow';

// The row asks RAQB which operators and widget a field/operator pair takes.
// Answering here keeps the test about the row rather than about RAQB's config
// resolution, which `config.test.ts` already covers.
/** Stands in for a field's async option loader. */
const ASYNC_FETCH = jest.fn();

jest.mock('./QueryBuilderCanvas.utils', () => ({
  ...jest.requireActual('./QueryBuilderCanvas.utils'),
  configUtils: {
    getFieldConfig: () => ({
      fieldSettings: {
        asyncFetch: ASYNC_FETCH,
        placeholder: 'Search',
        useAsyncSearch: true,
      },
      type: 'text',
    }),
    // RAQB's merged widget config; the date widget reads its formats from here.
    getFieldWidgetConfig: () => ({
      dateFormat: 'DD-MM-YYYY',
      valueFormat: 'YYYY-MM-DDTHH:mm:ssZ',
      valuePlaceholder: 'Enter value',
    }),
    getOperatorsForField: () => ['==', 'between', 'unwidgeted'],
    getWidgetForFieldOp: (_config: unknown, _field: string, operator: string) =>
      operator === 'unwidgeted' ? undefined : 'text',
  },
}));

/** Every prop set the config's widget factory was called with. */
const widgetProps: Record<string, unknown>[] = [];

const actions = {
  removeRule: jest.fn(),
  setField: jest.fn(),
  setOperator: jest.fn(),
  setValue: jest.fn(),
} as unknown as Actions;

/**
 * Reports the moment it is asked to change, so no combobox is involved. The
 * testid defaults per renderer exactly as `QueryBuilderOMConfig` does, since
 * that is where a row's field and operator controls get theirs.
 */
const renderSelectStub = (defaultTestId: string) => (props: FieldProps) =>
  (
    <button
      data-testid={
        (props as unknown as { dataTestId?: string }).dataTestId ??
        defaultTestId
      }
      type="button"
      onClick={() => props.setField('picked')}>
      {String(props.selectedKey ?? '')}
    </button>
  );

const config = {
  fields: { name: { label: 'Name' } },
  operators: {
    '==': { label: '==' },
    between: { cardinality: 2, label: 'Between' },
    unwidgeted: { label: 'Is Set' },
  },
  settings: {
    renderField: renderSelectStub('advanced-search-field-select'),
    renderOperator: renderSelectStub('advanced-search-operator-select'),
  },
  widgets: {
    text: {
      factory: (props: { value?: unknown; setValue: (v: string) => void }) => {
        widgetProps.push(props as unknown as Record<string, unknown>);

        return (
          <input
            aria-label="value"
            data-testid="value-widget"
            value={String(props.value ?? '')}
            onChange={(event) => props.setValue(event.target.value)}
          />
        );
      },
    },
  },
} as unknown as Config;

const context = {
  actions,
  allowGroups: false,
  canRemoveRule: true,
  config,
  preset: EXPLORE_BUTTON_PRESET,
  readonly: false,
  ruleIndexById: {},
  showConjunction: true,
  surface: QUERY_BUILDER_SURFACE.SUBTLE,
};

const utils = jest.requireMock('./QueryBuilderCanvas.utils');
const realConfigUtils = { ...utils.configUtils };

afterEach(() => {
  Object.assign(utils.configUtils, realConfigUtils);
  widgetProps.length = 0;
});

const renderRow = (rule: Record<string, unknown> = {}, overrides = {}) =>
  render(
    <QueryBuilderRuleRow
      cells={[
        {
          field: ((rule.properties as { field?: string } | undefined)?.field ??
            null) as string | null,
          prefix: '',
          path: ['root', 'r1'],
        },
      ]}
      context={{ ...context, ...overrides }}
      path={['root', 'r1']}
      rule={rule}
    />
  );

describe('QueryBuilderRuleRow', () => {
  it('should keep a control in the value column before a widget is named', () => {
    // An empty gap where a control belongs reads as a rendering fault, so the
    // column holds a disabled stand-in until the field and operator pick one.
    renderRow();

    const value = screen.getByTestId('advanced-search-value');

    expect(value).not.toBeEmptyDOMElement();
    expect(value.querySelector('button')).toBeDisabled();
  });

  it('should label its three columns and address them by testid', () => {
    renderRow();

    expect(screen.getByText('label.field')).toBeInTheDocument();
    expect(screen.getByText('label.operator')).toBeInTheDocument();
    // the column label, not the placeholder the empty value control shows
    expect(
      screen.getByText('label.value', { selector: 'span' })
    ).toBeInTheDocument();
    expect(screen.getByTestId('advanced-search-value')).toBeInTheDocument();
  });

  it('should set the field it is asked for', () => {
    renderRow();

    fireEvent.click(screen.getByTestId('advanced-search-field-select'));

    expect(actions.setField).toHaveBeenCalledWith(['root', 'r1'], 'picked');
  });

  it('should set the operator it is asked for', () => {
    renderRow({ properties: { field: 'name' } });

    fireEvent.click(screen.getByTestId('advanced-search-operator-select'));

    expect(actions.setOperator).toHaveBeenCalledWith(['root', 'r1'], 'picked');
  });

  it('should keep the operator column wide enough to read its label', () => {
    renderRow({ properties: { field: 'name' } });

    const operatorColumn = screen
      .getByText('label.operator')
      .closest('.tw\\:min-w-\\[140px\\]');

    expect(operatorColumn).toContainElement(
      screen.getByTestId('advanced-search-operator-select')
    );
  });

  it('should leave the value column empty until a field and operator are set', () => {
    renderRow({ properties: { field: 'name' } });

    expect(screen.queryByTestId('value-widget')).not.toBeInTheDocument();
  });

  it('should render the widget the config names, seeded with the stored value', () => {
    renderRow({
      properties: { field: 'name', operator: '==', value: ['stored'] },
    });

    expect(screen.getByTestId('value-widget')).toHaveValue('stored');
  });

  it('should report an edited value against the slot it came from', () => {
    renderRow({
      properties: {
        field: 'name',
        operator: '==',
        value: ['stored'],
        valueType: ['text'],
      },
    });

    fireEvent.change(screen.getByTestId('value-widget'), {
      target: { value: 'typed' },
    });

    expect(actions.setValue).toHaveBeenCalledWith(
      ['root', 'r1'],
      0,
      'typed',
      'text'
    );
  });

  it('should tell each widget which value slot it owns', () => {
    // The regression this guards: widgets name themselves with `delta`
    // (`query-date-value-0`), so omitting it leaves them unaddressable and
    // makes the two widgets of a between-operator indistinguishable.
    renderRow({ properties: { field: 'name', operator: '==', value: ['x'] } });

    expect(widgetProps.at(-1)).toMatchObject({
      // `fieldSettings` carries the async option loader; a value widget that
      // never receives it renders an empty "No data" dropdown.
      asyncFetch: ASYNC_FETCH,
      delta: 0,
      field: 'name',
      operator: '==',
      placeholder: 'Search',
      useAsyncSearch: true,
    });
  });

  describe('value options scope', () => {
    const SCOPED_FETCH = jest.fn();
    const withScope = jest.fn(() => SCOPED_FETCH);
    const SCOPE_FILTER = '{"query":{"term":{"service":"a"}}}';
    const rule = { id: 'r1', properties: { field: 'name', operator: '==' } };

    const FIELD_FETCH = Object.assign(jest.fn(), { withScope });
    const scopeOf = (queryFilter: string | undefined, isDeleted = false) => ({
      searchIndex: ['all', 'dataContract'],
      getQueryFilter: jest.fn(() => queryFilter),
      isDeleted: () => isDeleted,
    });

    beforeEach(() => {
      withScope.mockClear();
      utils.configUtils.getFieldConfig = () => ({
        fieldSettings: { asyncFetch: FIELD_FETCH, useAsyncSearch: true },
        type: 'text',
      });
    });

    it('should hand the widget a fetch narrowed to what the other rules allow', () => {
      const valueScope = scopeOf(SCOPE_FILTER);

      renderRow(rule, { valueScope });

      expect(valueScope.getQueryFilter).toHaveBeenCalledWith('r1');
      expect(withScope).toHaveBeenCalledWith({
        searchIndex: ['all', 'dataContract'],
        field: 'name',
        queryFilter: SCOPE_FILTER,
        deleted: false,
      });
      expect(widgetProps.at(-1)?.asyncFetch).toBe(SCOPED_FETCH);
    });

    it('should keep the field fetch when nothing narrows the rule', () => {
      renderRow(rule, { valueScope: scopeOf(undefined) });

      expect(withScope).not.toHaveBeenCalled();
      expect(widgetProps.at(-1)?.asyncFetch).toBe(FIELD_FETCH);
    });

    it('should keep the field fetch for a caller that does not narrow', () => {
      renderRow(rule);

      expect(withScope).not.toHaveBeenCalled();
      expect(widgetProps.at(-1)?.asyncFetch).toBe(FIELD_FETCH);
    });

    it('should ask for deleted assets when another rule requires them', () => {
      renderRow(rule, { valueScope: scopeOf(SCOPE_FILTER, true) });

      expect(withScope).toHaveBeenCalledWith(
        expect.objectContaining({ deleted: true })
      );
    });

    it('should not format the tree for a field that cannot narrow', () => {
      const valueScope = scopeOf(SCOPE_FILTER);
      utils.configUtils.getFieldConfig = () => ({
        fieldSettings: { asyncFetch: jest.fn(), useAsyncSearch: true },
        type: 'text',
      });

      renderRow(rule, { valueScope });

      expect(valueScope.getQueryFilter).not.toHaveBeenCalled();
    });

    it('should reuse the narrowed fetch while the constraints stay the same', () => {
      const valueScope = scopeOf(SCOPE_FILTER);
      const { rerender } = renderRow(rule, { valueScope });

      rerender(
        <QueryBuilderRuleRow
          cells={[{ field: 'name', prefix: '', path: ['root', 'r1'] }]}
          context={{ ...context, valueScope } as never}
          path={['root', 'r1']}
          rule={{ ...rule, properties: { ...rule.properties, value: ['x'] } }}
        />
      );

      expect(withScope).toHaveBeenCalledTimes(1);
    });
  });

  it('should give a two-valued operator a widget per value', () => {
    renderRow({
      properties: { field: 'name', operator: 'between', value: [1, 9] },
    });

    expect(screen.getAllByTestId('value-widget')).toHaveLength(2);
  });

  it('should fall back to a text value type when the rule records none', () => {
    renderRow({ properties: { field: 'name', operator: '==', value: [''] } });

    fireEvent.change(screen.getByTestId('value-widget'), {
      target: { value: 'x' },
    });

    expect(actions.setValue).toHaveBeenCalledWith(
      ['root', 'r1'],
      0,
      'x',
      'text'
    );
  });

  it('should render no value cell for an operator that takes none', () => {
    renderRow({ properties: { field: 'name', operator: 'unwidgeted' } });

    expect(screen.queryByTestId('value-widget')).not.toBeInTheDocument();
  });

  it('should remove the rule it belongs to', () => {
    renderRow();

    fireEvent.click(screen.getByTestId('advanced-search-delete-rule'));

    expect(actions.removeRule).toHaveBeenCalledWith(['root', 'r1']);
  });

  it('should draw the delete control red unless the preset asks for a plain button', () => {
    const { unmount } = renderRow();

    expect(screen.getByTestId('advanced-search-delete-rule')).toHaveClass(
      'tw:text-error-primary'
    );

    unmount();
    renderRow(
      {},
      { preset: { ...EXPLORE_BUTTON_PRESET, delRuleColor: 'secondary' } }
    );

    expect(screen.getByTestId('advanced-search-delete-rule')).not.toHaveClass(
      'tw:text-error-primary'
    );
  });

  it('should withhold the delete control from the last remaining rule', () => {
    renderRow({}, { canRemoveRule: false });

    expect(
      screen.queryByTestId('advanced-search-delete-rule')
    ).not.toBeInTheDocument();
  });

  it('should offer no operators when the field admits none', () => {
    utils.configUtils.getOperatorsForField = () => null;
    renderRow({ properties: { field: 'name' } });

    expect(
      screen.getByTestId('advanced-search-operator-select')
    ).toBeInTheDocument();
  });

  it('should name an operator by its key when the config gives no label', () => {
    renderRow(
      { properties: { field: 'name' } },
      { config: { ...config, operators: {} } as unknown as Config }
    );

    expect(
      screen.getByTestId('advanced-search-operator-select')
    ).toBeInTheDocument();
  });

  it('should say no value is needed for an operator that declares no value slot', () => {
    // "Is set" takes no value, so the column says so instead of showing an empty, disabled box.
    renderRow(
      { properties: { field: 'name', operator: '==' } },
      {
        config: {
          ...config,
          operators: { '==': { cardinality: 0, label: '==' } },
        } as unknown as Config,
      }
    );

    expect(screen.queryByTestId('value-widget')).not.toBeInTheDocument();
    expect(screen.getByTestId('advanced-search-value')).toHaveTextContent(
      'label.no-value-needed'
    );
  });

  it('should render no widget when the named one is not registered', () => {
    renderRow(
      { properties: { field: 'name', operator: '==' } },
      { config: { ...config, widgets: {} } as unknown as Config }
    );

    expect(screen.queryByTestId('value-widget')).not.toBeInTheDocument();
  });

  it('should render a widget for a field that carries no settings', () => {
    utils.configUtils.getFieldConfig = () => null;
    renderRow({ properties: { field: 'name', operator: '==' } });

    expect(screen.getByTestId('value-widget')).toBeInTheDocument();
  });

  it('should render an empty widget for a rule with no value yet', () => {
    renderRow({ properties: { field: 'name', operator: '==' } });

    expect(screen.getByTestId('value-widget')).toHaveValue('');
  });

  it('should withhold the delete control when readonly', () => {
    renderRow({}, { readonly: true });

    expect(
      screen.queryByTestId('advanced-search-delete-rule')
    ).not.toBeInTheDocument();
  });
});
