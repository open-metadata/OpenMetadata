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

import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useForm } from 'react-hook-form';
import { InheritedPropertyEntry } from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import { GlossaryTermFormValues } from '../../../Glossary/AddGlossaryTermForm/AddGlossaryTermForm.interface';
import {
  buildGlossaryTermSavePayload,
  GLOSSARY_TERM_FORM_DEFAULTS,
} from '../../../Glossary/AddGlossaryTermForm/AddGlossaryTermForm.utils';
import GlossaryTermPropertiesFormSection from './GlossaryTermPropertiesFormSection';

const inherited = [
  {
    property: {
      name: 'regulatoryScope',
      displayName: 'Regulatory scope',
      datatype: 'enum',
      enumValues: ['GDPR', 'CCPA'],
    },
    declaredBy: { id: 'c', name: 'Customer', type: 'glossaryTerm' },
  },
  {
    property: {
      name: 'steward',
      displayName: 'Steward',
      datatype: 'string',
      required: true,
    },
    declaredBy: { id: 'g', name: 'Sales', type: 'glossary' },
  },
] as unknown as InheritedPropertyEntry[];

const onSubmit = jest.fn();

const Harness = ({
  inheritedProperties = inherited,
  canCreateProperty = false,
}: {
  inheritedProperties?: InheritedPropertyEntry[];
  canCreateProperty?: boolean;
}) => {
  const form = useForm<GlossaryTermFormValues>({
    defaultValues: GLOSSARY_TERM_FORM_DEFAULTS,
  });

  return (
    <form noValidate onSubmit={form.handleSubmit(onSubmit)}>
      <GlossaryTermPropertiesFormSection
        canCreateProperty={canCreateProperty}
        form={form}
        inheritedProperties={inheritedProperties}
      />
      <button data-testid="submit" type="submit">
        submit
      </button>
    </form>
  );
};

const renderWithoutProperties = (canCreateProperty: boolean) =>
  render(
    <Harness canCreateProperty={canCreateProperty} inheritedProperties={[]} />
  );

describe('GlossaryTermPropertiesFormSection', () => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

  beforeEach(() => onSubmit.mockClear());

  it('renders nothing without inherited properties when the user cannot create one', () => {
    renderWithoutProperties(false);

    expect(screen.queryByText(/propert/i)).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('glossary-term-properties-section')
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('add-property-row')).not.toBeInTheDocument();
  });

  it('offers only an add action without inherited properties when the user can create one', async () => {
    renderWithoutProperties(true);

    expect(screen.getByTestId('add-property-row')).toBeInTheDocument();
    expect(screen.queryByText('label.property-plural')).not.toBeInTheDocument();
    expect(
      screen.queryByText('message.glossary-term-properties-create-note')
    ).not.toBeInTheDocument();

    await user.click(screen.getByTestId('add-property-row'));

    expect(
      screen.getByTestId('glossary-term-properties-section')
    ).toBeInTheDocument();
    expect(screen.getByTestId('property-name-0')).toBeInTheDocument();
  });

  it.each([
    [false, false],
    [true, true],
  ])(
    'offers adding a property below inherited ones only with CreateProperty (granted: %s)',
    (granted, offered) => {
      render(<Harness canCreateProperty={granted} />);

      expect(screen.queryByTestId('add-property-row') !== null).toBe(offered);
      expect(
        screen.queryByText('message.glossary-term-properties-create-note') !==
          null
      ).toBe(offered);
      expect(
        screen.getByTestId('glossary-term-properties-section')
      ).toBeInTheDocument();
    }
  );

  it('names the property and allowed values fields for screen readers', async () => {
    render(<Harness canCreateProperty />);

    await user.click(screen.getByTestId('add-property-row'));
    await user.click(screen.getByRole('button', { name: /label.type/ }));
    await user.click(await screen.findByRole('option', { name: 'label.enum' }));

    expect(screen.getByRole('textbox', { name: 'label.property-name' })).toBe(
      screen.getByTestId('property-name-0')
    );
    expect(screen.getByRole('textbox', { name: 'label.allowed-values' })).toBe(
      screen.getByTestId('property-enum-values-0')
    );
  });

  it('lists what the term gets with its source and an empty value field', () => {
    render(<Harness canCreateProperty />);

    const row = screen.getByTestId('inherited-property-regulatoryScope');
    const fromGlossary = screen.getByTestId('inherited-property-steward');

    expect(row).toHaveTextContent('Regulatory scope');
    expect(row).toHaveTextContent('Customer');
    expect(fromGlossary).toHaveTextContent('label.from-glossary');
    expect(
      screen.getByText('message.glossary-term-properties-create-note')
    ).toBeInTheDocument();
  });

  it('sends a value typed for a property from above, with no definition', async () => {
    render(<Harness />);

    await user.type(screen.getByTestId('inherited-value-steward'), 'Ana');
    await user.click(
      screen.getByRole('button', { name: /label.value-for-this-term/ })
    );
    await user.click(await screen.findByRole('option', { name: 'CCPA' }));
    await user.click(screen.getByTestId('submit'));

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    const payload = buildGlossaryTermSavePayload({
      values: {
        ...(onSubmit.mock.calls[0][0] as GlossaryTermFormValues),
        name: 'Phone',
        description: 'd',
      },
      editMode: false,
      inheritedProperties: inherited,
    });

    expect(payload.propertyValues).toEqual({
      steward: ['Ana'],
      regulatoryScope: ['CCPA'],
    });
    expect(payload).not.toHaveProperty('propertyDefinitions');
  });

  it('blocks submit until a required property from above has a value', async () => {
    render(<Harness />);

    await user.click(screen.getByTestId('submit'));

    expect(
      await screen.findByText('message.glossary-term-property-value-required')
    ).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();

    await user.type(screen.getByTestId('inherited-value-steward'), 'Ana');
    await user.click(screen.getByTestId('submit'));

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));
  });

  it('submits the declared properties and values as create fields', async () => {
    render(<Harness canCreateProperty />);

    await user.type(screen.getByTestId('inherited-value-steward'), 'Ana');
    await user.click(screen.getByTestId('add-property-row'));
    await user.type(screen.getByTestId('property-name-0'), 'Owner team');
    await user.type(screen.getByTestId('property-value-0'), 'Payments');
    await user.click(screen.getByTestId('submit'));

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    const values = onSubmit.mock.calls[0][0] as GlossaryTermFormValues;

    expect(
      buildGlossaryTermSavePayload({
        values: { ...values, name: 'Phone', description: 'd' },
        editMode: false,
        inheritedProperties: inherited,
      })
    ).toEqual(
      expect.objectContaining({
        propertyDefinitions: [
          { name: 'Owner team', displayName: 'Owner team', datatype: 'string' },
        ],
        propertyValues: { steward: ['Ana'], 'Owner team': ['Payments'] },
      })
    );
  });

  it('blocks submit when a row repeats an inherited name', async () => {
    render(<Harness canCreateProperty />);

    await user.type(screen.getByTestId('inherited-value-steward'), 'Ana');
    await user.click(screen.getByTestId('add-property-row'));
    await user.type(screen.getByTestId('property-name-0'), 'regulatoryscope');
    await user.click(screen.getByTestId('submit'));

    expect(
      await screen.findByText('message.glossary-term-property-name-exists')
    ).toBeInTheDocument();
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it('ignores a row left blank', async () => {
    render(<Harness canCreateProperty />);

    await user.type(screen.getByTestId('inherited-value-steward'), 'Ana');
    await user.click(screen.getByTestId('add-property-row'));
    await user.click(screen.getByTestId('submit'));

    await waitFor(() => expect(onSubmit).toHaveBeenCalledTimes(1));

    expect(
      buildGlossaryTermSavePayload({
        values: {
          ...(onSubmit.mock.calls[0][0] as GlossaryTermFormValues),
          name: 'Phone',
          description: 'd',
        },
        editMode: false,
      })
    ).not.toHaveProperty('propertyDefinitions');
  });
});
