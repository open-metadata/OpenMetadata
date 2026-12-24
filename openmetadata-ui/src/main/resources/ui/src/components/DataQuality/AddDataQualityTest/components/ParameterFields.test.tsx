/*
 *  Copyright 2025 Collate.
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
import { HookForm } from '@openmetadata/ui-core-components';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { useForm } from 'react-hook-form';
import { Table } from '../../../../generated/entity/data/table';
import {
  Rule,
  TestDataType,
  TestDefinition,
} from '../../../../generated/tests/testDefinition';
import ParameterFields from './ParameterFields';
import { FormValues } from './TestCaseFormV1.interface';

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Trash01: () => <span data-testid="trash-icon" />,
}));

const renderWithForm = (
  definition: TestDefinition,
  table?: Table,
  onSubmit?: (values: FormValues) => void,
  testDefinitionDoc?: string,
  isDimensionalTest?: boolean,
  defaultValues?: Partial<FormValues>
) => {
  const Wrapper = () => {
    const form = useForm<FormValues>({ defaultValues });
    const handleSubmit = onSubmit ?? jest.fn();

    return (
      <HookForm
        form={form}
        renderFieldDoc={(markdown) => (
          <div data-testid="field-doc-content">{markdown}</div>
        )}
        showFieldDocs={Boolean(testDefinitionDoc)}
        onSubmit={form.handleSubmit(handleSubmit)}>
        <ParameterFields
          definition={definition}
          form={form}
          isDimensionalTest={isDimensionalTest}
          table={table}
          testDefinitionDoc={testDefinitionDoc}
        />
        <button type="submit">submit</button>
      </HookForm>
    );
  };

  return render(<Wrapper />);
};

describe('ParameterFields', () => {
  it('renders a text input for a String parameter with its label', () => {
    const definition = {
      name: 'columnValuesToBeNotNull',
      parameterDefinition: [
        {
          name: 'minValue',
          displayName: 'Min Value',
          dataType: TestDataType.String,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Min Value')).toBeInTheDocument();
    expect(
      screen.getByPlaceholderText('message.enter-a-field')
    ).toBeInTheDocument();
  });

  it('falls back to a text input for parameter types without dedicated handling', () => {
    const definition = {
      name: 'tableDataToBeFresh',
      parameterDefinition: [
        {
          name: 'maxAge',
          displayName: 'Max Age',
          dataType: TestDataType.Timestamp,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Max Age')).toBeInTheDocument();
    expect(screen.getByTestId('parameter-maxAge')).toBeInTheDocument();
  });

  it('binds the sql expression editor to the form value', async () => {
    const definition = {
      name: 'tableCustomSQLQuery',
      parameterDefinition: [
        {
          name: 'sqlExpression',
          displayName: 'SQL Expression',
          dataType: TestDataType.String,
          required: true,
        },
      ],
    } as TestDefinition;

    const handleSubmit = jest.fn();
    renderWithForm(definition, undefined, handleSubmit);

    expect(screen.getByTestId('parameter-sqlExpression')).toBeInTheDocument();

    // Required + empty: submit must be blocked with the field error.
    fireEvent.click(screen.getByText('submit'));
    await waitFor(() => {
      expect(
        screen.getByText('message.field-text-is-required')
      ).toBeInTheDocument();
    });

    expect(handleSubmit).not.toHaveBeenCalled();
  });

  it('renders a select offering the option values for an option parameter', () => {
    const definition = {
      name: 'columnValueLengthsToBeBetween',
      parameterDefinition: [
        {
          name: 'matchEnum',
          displayName: 'Match Enum',
          dataType: TestDataType.String,
          optionValues: ['ANY', 'ALL'],
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Match Enum')).toBeInTheDocument();

    const options = screen
      .getAllByRole('option', { hidden: true })
      .map((option) => option.textContent);

    expect(options).toContain('ANY');
    expect(options).toContain('ALL');
  });

  it('renders a switch with the label for a Boolean parameter', () => {
    const definition = {
      name: 'tableColumnCountToEqual',
      parameterDefinition: [
        {
          name: 'caseSensitive',
          displayName: 'Case Sensitive',
          dataType: TestDataType.Boolean,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Case Sensitive')).toBeInTheDocument();
    expect(
      screen.getByRole('switch', { name: 'Case Sensitive' })
    ).toBeInTheDocument();
  });

  it.each([
    ['10', '5'],
    ['10', '0'],
    ['0', '-5'],
  ])(
    'surfaces the validation message for min %s and max %s on a GreaterThanOrEquals rule',
    async (min, max) => {
      const definition = {
        name: 'columnValuesToBeBetween',
        parameterDefinition: [
          {
            name: 'minValue',
            displayName: 'Min Value',
            dataType: TestDataType.Number,
          },
          {
            name: 'maxValue',
            displayName: 'Max Value',
            dataType: TestDataType.Number,
            validationRule: {
              parameterField: 'minValue',
              rule: Rule.GreaterThanOrEquals,
            },
          },
        ],
      } as TestDefinition;

      renderWithForm(definition);

      const minInput = screen.getByRole('spinbutton', { name: 'Min Value' });
      const maxInput = screen.getByRole('spinbutton', { name: 'Max Value' });

      await act(async () => {
        fireEvent.change(minInput, { target: { value: min } });
        fireEvent.change(maxInput, { target: { value: max } });
      });

      await act(async () => {
        fireEvent.click(screen.getByText('submit'));
      });

      await waitFor(() => {
        expect(
          screen.getByText('message.maximum-value-error')
        ).toBeInTheDocument();
      });
    }
  );

  it('skips the GreaterThanOrEquals rule once the dependent field is cleared', async () => {
    const onSubmit = jest.fn();
    const definition = {
      name: 'columnValuesToBeBetween',
      parameterDefinition: [
        {
          name: 'minValue',
          displayName: 'Min Value',
          dataType: TestDataType.Number,
        },
        {
          name: 'maxValue',
          displayName: 'Max Value',
          dataType: TestDataType.Number,
          validationRule: {
            parameterField: 'minValue',
            rule: Rule.GreaterThanOrEquals,
          },
        },
      ],
    } as TestDefinition;

    renderWithForm(definition, undefined, onSubmit);

    const minInput = screen.getByRole('spinbutton', { name: 'Min Value' });

    // A cleared number input holds '', which Number() would read as 0.
    await act(async () => {
      fireEvent.change(minInput, { target: { value: '5' } });
      fireEvent.change(minInput, { target: { value: '' } });
      fireEvent.change(screen.getByRole('spinbutton', { name: 'Max Value' }), {
        target: { value: '-5' },
      });
    });

    await act(async () => {
      fireEvent.click(screen.getByText('submit'));
    });

    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalled();
    });

    expect(
      screen.queryByText('message.maximum-value-error')
    ).not.toBeInTheDocument();
  });

  it('renders one row by default for an Array parameter', () => {
    const definition = {
      name: 'columnValuesToBeInSet',
      parameterDefinition: [
        {
          name: 'allowedValues',
          displayName: 'Allowed Values',
          dataType: TestDataType.Array,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Allowed Values')).toBeInTheDocument();
    expect(screen.getAllByRole('textbox')).toHaveLength(1);
  });

  it('appends a new row when the add button is clicked for an Array parameter', async () => {
    const definition = {
      name: 'columnValuesToBeInSet',
      parameterDefinition: [
        {
          name: 'allowedValues',
          displayName: 'Allowed Values',
          dataType: TestDataType.Array,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getAllByRole('textbox')).toHaveLength(1);

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-allowedValues'));
    });

    expect(screen.getAllByRole('textbox')).toHaveLength(2);
    // Row fields keep an empty label so each row is named by its own index.
    expect(
      screen.getByRole('textbox', { name: 'Allowed Values 1' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('textbox', { name: 'Allowed Values 2' })
    ).toBeInTheDocument();
  });

  it('removes a row when its remove button is clicked for an Array parameter', async () => {
    const definition = {
      name: 'columnValuesToBeInSet',
      parameterDefinition: [
        {
          name: 'allowedValues',
          displayName: 'Allowed Values',
          dataType: TestDataType.Array,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-allowedValues'));
    });

    expect(screen.getAllByRole('textbox')).toHaveLength(2);

    await act(async () => {
      fireEvent.click(screen.getByTestId('remove-allowedValues-0'));
    });

    expect(screen.getAllByRole('textbox')).toHaveLength(1);
  });

  it('serializes Array param values as array of {value} objects on submit', async () => {
    const capturedValues: FormValues[] = [];

    const definition = {
      name: 'columnValuesToBeInSet',
      parameterDefinition: [
        {
          name: 'allowedValues',
          displayName: 'Allowed Values',
          dataType: TestDataType.Array,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition, undefined, (values) =>
      capturedValues.push(values)
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-allowedValues'));
    });

    const inputs = screen.getAllByRole('textbox');

    await act(async () => {
      fireEvent.change(inputs[0], { target: { value: 'x' } });
      fireEvent.change(inputs[1], { target: { value: 'y' } });
    });

    await act(async () => {
      fireEvent.click(screen.getByText('submit'));
    });

    await waitFor(() => {
      expect(capturedValues).toHaveLength(1);
    });

    expect(capturedValues[0].params?.allowedValues).toEqual([
      { value: 'x' },
      { value: 'y' },
    ]);
  });

  it('renders one row by default for a Set parameter', () => {
    const definition = {
      name: 'columnValuesToBeInSet',
      parameterDefinition: [
        {
          name: 'forbiddenValues',
          displayName: 'Forbidden Values',
          dataType: TestDataType.Set,
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    expect(screen.getByText('Forbidden Values')).toBeInTheDocument();
    expect(screen.getAllByRole('textbox')).toHaveLength(1);
  });

  it('surfaces the test definition doc in the field doc popover on focus', async () => {
    const definition = {
      name: 'tableColumnCountToBeBetween',
      parameterDefinition: [
        {
          name: 'min',
          displayName: 'Min',
          dataType: TestDataType.String,
          description: 'The per-parameter description (should be overridden).',
        },
      ],
    } as TestDefinition;

    renderWithForm(
      definition,
      undefined,
      undefined,
      'Selected test definition doc'
    );

    fireEvent.focus(screen.getByTestId('parameter-min'));

    // The parameter popover shows the selected test definition's doc (matching
    // the classic drawer), not the individual parameter description.
    expect(await screen.findByTestId('field-doc-content')).toHaveTextContent(
      'Selected test definition doc'
    );
  });

  it('labels the custom SQL operator options as sentences, not symbols', () => {
    const definition = {
      name: 'tableCustomSQLQuery',
      parameterDefinition: [
        {
          name: 'operator',
          displayName: 'Operator',
          dataType: TestDataType.String,
          optionValues: ['<=', '>'],
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    const options = screen
      .getAllByRole('option', { hidden: true })
      .map((option) => option.textContent);

    // The mocked `t` echoes the key back, which is the point: the label comes
    // from the catalog while the stored id stays the raw symbol.
    expect(options).toContain('label.threshold-operator-at-most');
    expect(options).toContain('label.threshold-operator-more-than');
    expect(options).not.toContain('<=');
  });

  it('renders the threshold and its unit as one row', () => {
    const definition = {
      name: 'columnValuesToBeNotNull',
      parameterDefinition: [
        {
          name: 'threshold',
          displayName: 'Failure Threshold',
          dataType: TestDataType.Number,
        },
        {
          name: 'dimensionFailurePolicy',
          displayName: 'Dimension Failure Policy',
          dataType: TestDataType.String,
          optionValues: ['OVERALL_ONLY', 'ANY_DIMENSION'],
        },
        {
          name: 'thresholdUnit',
          displayName: 'Threshold Unit',
          dataType: TestDataType.String,
          optionValues: ['ABSOLUTE', 'PERCENTAGE'],
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    const thresholdRow = screen.getByTestId('threshold-row');

    // The unit is declared after `dimensionFailurePolicy` but renders beside
    // the threshold it qualifies, and only once.
    expect(thresholdRow).toContainElement(
      screen.getByTestId('parameter-threshold')
    );
    expect(thresholdRow).toContainElement(
      screen.getByTestId('parameter-thresholdUnit')
    );
    expect(screen.getAllByTestId('parameter-thresholdUnit')).toHaveLength(1);
  });

  describe('dimensionFailurePolicy', () => {
    const definition = {
      name: 'columnValuesToBeNotNull',
      parameterDefinition: [
        {
          name: 'threshold',
          displayName: 'Failure Threshold',
          dataType: TestDataType.Number,
        },
        {
          name: 'dimensionFailurePolicy',
          displayName: 'Dimension Failure Policy',
          dataType: TestDataType.String,
          optionValues: ['OVERALL_ONLY', 'ANY_DIMENSION'],
        },
      ],
    } as TestDefinition;

    it('is hidden on a table or column test', () => {
      renderWithForm(definition);

      expect(screen.getByTestId('parameter-threshold')).toBeInTheDocument();
      expect(
        screen.queryByTestId('parameter-dimensionFailurePolicy')
      ).not.toBeInTheDocument();
    });

    it('is shown on a dimension-level test, with its options as sentences', () => {
      renderWithForm(definition, undefined, undefined, undefined, true);

      expect(
        screen.getByTestId('parameter-dimensionFailurePolicy')
      ).toBeInTheDocument();

      const options = screen
        .getAllByRole('option', { hidden: true })
        .map((option) => option.textContent);

      expect(options).toContain('label.dimension-failure-policy-overall-only');
      expect(options).toContain('label.dimension-failure-policy-any-dimension');
      expect(options).not.toContain('ANY_DIMENSION');
    });
  });

  describe('minRowsPerDimension', () => {
    const definition = {
      name: 'columnValuesToBeNotNull',
      parameterDefinition: [
        {
          name: 'dimensionFailurePolicy',
          displayName: 'Dimension Failure Policy',
          dataType: TestDataType.String,
          optionValues: ['OVERALL_ONLY', 'ANY_DIMENSION'],
        },
        {
          name: 'minRowsPerDimension',
          displayName: 'Minimum Rows per Dimension',
          dataType: TestDataType.Int,
        },
      ],
    } as TestDefinition;

    const renderWithRollUp = (
      params: Record<string, string>,
      isDimensionalTest = true
    ) =>
      renderWithForm(
        definition,
        undefined,
        undefined,
        undefined,
        isDimensionalTest,
        { params } as Partial<FormValues>
      );

    it('is shown under ANY_DIMENSION with a PERCENTAGE threshold', () => {
      renderWithRollUp({
        dimensionFailurePolicy: 'ANY_DIMENSION',
        thresholdUnit: 'PERCENTAGE',
      });

      expect(
        screen.getByTestId('parameter-minRowsPerDimension')
      ).toBeInTheDocument();
    });

    it.each([
      [
        'under OVERALL_ONLY',
        { dimensionFailurePolicy: 'OVERALL_ONLY', thresholdUnit: 'PERCENTAGE' },
        true,
      ],
      [
        'with an ABSOLUTE threshold',
        { dimensionFailurePolicy: 'ANY_DIMENSION', thresholdUnit: 'ABSOLUTE' },
        true,
      ],
      [
        'without a threshold unit',
        { dimensionFailurePolicy: 'ANY_DIMENSION' },
        true,
      ],
      [
        'on a test without dimensions',
        {
          dimensionFailurePolicy: 'ANY_DIMENSION',
          thresholdUnit: 'PERCENTAGE',
        },
        false,
      ],
    ])('is hidden %s', (_, params, isDimensionalTest) => {
      renderWithRollUp(params, isDimensionalTest);

      expect(
        screen.queryByTestId('parameter-minRowsPerDimension')
      ).not.toBeInTheDocument();
    });
  });

  it.each([
    [
      'columnValuesToMatchRegex',
      'label.threshold-noun-rows',
      'label.threshold-unit-percentage',
    ],
    [
      'columnValueMeanToBeBetween',
      'label.threshold-noun-units',
      'label.threshold-unit-percentage',
    ],
  ])(
    'labels the threshold unit contextually for %s',
    (name, absoluteLabel, percentageLabel) => {
      const definition = {
        name,
        parameterDefinition: [
          {
            name: 'thresholdUnit',
            displayName: 'Threshold Unit',
            dataType: TestDataType.String,
            optionValues: ['ABSOLUTE', 'PERCENTAGE'],
          },
        ],
      } as TestDefinition;

      renderWithForm(definition);

      const options = screen
        .getAllByRole('option', { hidden: true })
        .map((option) => option.textContent);

      // The mocked `t` echoes keys back: ABSOLUTE resolves to the contextual
      // noun, PERCENTAGE to the share sentence built around it.
      expect(options).toContain(absoluteLabel);
      expect(options).toContain(percentageLabel);
      expect(options).not.toContain('ABSOLUTE');
    }
  );

  it('lets custom SQL pick a percentage threshold unit', async () => {
    const definition = {
      name: 'tableCustomSQLQuery',
      parameterDefinition: [
        {
          name: 'thresholdUnit',
          displayName: 'Threshold Unit',
          dataType: TestDataType.String,
          optionValues: ['ABSOLUTE', 'PERCENTAGE'],
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    await act(async () => {
      fireEvent.click(
        within(screen.getByTestId('parameter-thresholdUnit')).getByRole(
          'button'
        )
      );
    });

    const percentage = screen
      .getAllByRole('option')
      .find(
        (option) =>
          option.textContent === 'label.threshold-unit-percentage' &&
          !(option instanceof HTMLOptionElement)
      );

    expect(percentage).toBeDefined();
    expect(percentage).not.toHaveAttribute('aria-disabled', 'true');
  });

  it('shows a threshold unit id it has no sentence for as stored', () => {
    const definition = {
      name: 'columnValuesToBeUnique',
      parameterDefinition: [
        {
          name: 'thresholdUnit',
          displayName: 'Threshold Unit',
          dataType: TestDataType.String,
          optionValues: ['ABSOLUTE', 'FURLONGS'],
        },
      ],
    } as TestDefinition;

    renderWithForm(definition);

    const options = screen
      .getAllByRole('option', { hidden: true })
      .map((option) => option.textContent);

    expect(options).toContain('FURLONGS');
  });
});
