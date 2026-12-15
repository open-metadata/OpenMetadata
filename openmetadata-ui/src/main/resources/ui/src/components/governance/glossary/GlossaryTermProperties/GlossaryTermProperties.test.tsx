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

import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useTranslation } from 'react-i18next';
import { Glossary } from '../../../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../../../generated/entity/data/glossaryTerm';
import { MOCK_PERMISSIONS } from '../../../../mocks/Glossary.mock';
import {
  getGlossariesById,
  getGlossaryPropertyImpact,
  patchGlossaries,
  patchGlossaryTerm,
} from '../../../../rest/glossaryAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import GlossaryTermProperties from './GlossaryTermProperties';

const mockContext = {
  data: {} as GlossaryTerm | Glossary,
  onUpdate: jest.fn(),
  isVersionView: false,
  permissions: MOCK_PERMISSIONS,
};

jest.mock('../../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest.fn().mockImplementation(() => mockContext),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../rest/glossaryAPI', () => ({
  getGlossariesById: jest.fn().mockResolvedValue({ propertyDefinitions: [] }),
  getGlossaryPropertyImpact: jest.fn(),
  getGlossaryTermsById: jest.fn(),
  patchGlossaries: jest.fn().mockResolvedValue({}),
  patchGlossaryTerm: jest.fn().mockResolvedValue({}),
  searchGlossaryPropertyReferences: jest.fn().mockResolvedValue([]),
}));

const ref = (id: string, name: string, type = 'glossaryTerm') => ({
  id,
  name,
  type,
});

const customer = ref('customer-id', 'Customer');
const phone = ref('phone-id', 'Phone');
const sales = ref('sales-id', 'Sales', 'glossary');

const owner = {
  name: 'ownerTeam',
  displayName: 'Owner team',
  datatype: 'string',
};
const scope = {
  name: 'regulatoryScope',
  displayName: 'Regulatory scope',
  datatype: 'enum',
  enumValues: ['GDPR', 'CCPA'],
};
const retention = {
  name: 'retentionDays',
  datatype: 'decimal',
  unit: 'days',
};
const steward = {
  name: 'steward',
  displayName: 'Steward',
  datatype: 'string',
  required: true,
};

const phoneTerm = {
  id: 'phone-id',
  name: 'Phone',
  fullyQualifiedName: 'Data.Customer.Phone',
  childrenCount: 2,
  propertyDefinitions: [retention],
  propertyValues: { retentionDays: ['365'] },
  effectiveProperties: [
    { property: steward, declaredBy: sales, inherited: true, values: [] },
    { property: owner, declaredBy: customer, inherited: true, values: [] },
    {
      property: scope,
      declaredBy: customer,
      inherited: true,
      values: ['CCPA'],
    },
    {
      property: retention,
      declaredBy: phone,
      inherited: false,
      values: ['365'],
    },
  ],
} as unknown as GlossaryTerm;

const salesGlossary = {
  id: 'sales-id',
  name: 'Sales',
  fullyQualifiedName: 'Sales',
  propertyDefinitions: [steward, retention],
} as unknown as Glossary;

const renderProperties = (
  data: GlossaryTerm | Glossary = phoneTerm,
  ownerType?: 'glossary'
) => {
  mockContext.data = data;

  return renderWithQueryClient(
    <GlossaryTermProperties ownerType={ownerType} />
  );
};

const row = (name: string) =>
  within(screen.getByTestId(`glossary-term-property-${name}`));

const echoTranslations = () =>
  (useTranslation as jest.Mock).mockReturnValue({
    t: (key: string, options?: Record<string, unknown>) =>
      `${key}${options ? JSON.stringify(options) : ''}`,
  });

describe('GlossaryTermProperties on a term', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockContext.permissions = MOCK_PERMISSIONS;
    mockContext.isVersionView = false;
  });

  it('shows only the term own value and where each definition comes from', () => {
    renderProperties();

    expect(row('retentionDays').getByText('365 days')).toBeInTheDocument();
    expect(row('retentionDays').getByText('label.defined-here')).toBeVisible();
    expect(row('regulatoryScope').getByText('CCPA')).toBeInTheDocument();
    expect(row('regulatoryScope').getByText('Customer')).toBeInTheDocument();
    expect(row('steward').getByText('label.from-glossary')).toBeVisible();
    expect(row('ownerTeam').queryByText('Payments')).not.toBeInTheDocument();
    expect(screen.queryByText('label.overridden-here')).not.toBeInTheDocument();
  });

  it('marks a required property with no value as missing', () => {
    renderProperties();

    expect(row('steward').getByText('label.missing-required')).toBeVisible();
    expect(
      screen.getByTestId('glossary-term-property-required-steward')
    ).toBeInTheDocument();
    expect(
      row('ownerTeam').queryByText('label.missing-required')
    ).not.toBeInTheDocument();
  });

  it('lists glossary properties first, then ancestors, then the term own', () => {
    renderProperties();

    const names = screen
      .getAllByTestId(/^glossary-term-property-[a-zA-Z]+$/)
      .map((element) => element.dataset.testid);

    expect(names).toEqual([
      'glossary-term-property-steward',
      'glossary-term-property-ownerTeam',
      'glossary-term-property-regulatoryScope',
      'glossary-term-property-retentionDays',
    ]);
  });

  it('summarizes sources and the missing count', () => {
    echoTranslations();
    renderProperties();

    expect(
      screen.getByTestId('glossary-term-properties-summary')
    ).toHaveTextContent(
      'message.glossary-term-properties-summary{"own":1,"terms":2,"glossary":1} · message.glossary-term-properties-missing{"count":1}'
    );
  });

  it('renders a URL value as a link and ignores non-http schemes', () => {
    const link = { name: 'runbook', displayName: 'Runbook', datatype: 'url' };
    renderProperties({
      ...phoneTerm,
      effectiveProperties: [
        {
          property: link,
          declaredBy: phone,
          inherited: false,
          values: ['https://wiki.acme.com/runbook'],
        },
        {
          property: { ...link, name: 'unsafe', displayName: 'Unsafe' },
          declaredBy: phone,
          inherited: false,
          values: ['javascript:alert(1)'],
        },
      ],
    } as unknown as GlossaryTerm);

    expect(
      screen.getByRole('link', { name: 'https://wiki.acme.com/runbook' })
    ).toHaveAttribute('href', 'https://wiki.acme.com/runbook');
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });

  it('offers the new datatypes and the required and child-term switches', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('add-property-button'));
    const group = screen.getByRole('radiogroup', { name: 'label.type' });

    expect(
      within(group).getByRole('radio', { name: 'label.long-text' })
    ).toBeInTheDocument();
    expect(
      within(group).getByRole('radio', { name: 'label.reference' })
    ).toBeInTheDocument();
    expect(screen.getByTestId('property-required')).toBeInTheDocument();
    expect(screen.getByTestId('property-inheritable')).toBeInTheDocument();
  });

  it('renders nothing when the term has no properties and the user cannot create one', () => {
    mockContext.permissions = { ...MOCK_PERMISSIONS, EditAll: false };
    const { container } = renderProperties({
      ...phoneTerm,
      effectiveProperties: [],
    });

    expect(container).toBeEmptyDOMElement();
    expect(screen.queryByText(/propert/i)).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('glossary-term-properties')
    ).not.toBeInTheDocument();
    expect(screen.queryByText(/properties-empty/)).not.toBeInTheDocument();
  });

  it('shows only an add action when the term has no properties and the user can create one', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties({ ...phoneTerm, effectiveProperties: [] });

    expect(screen.getByTestId('add-property-button')).toBeInTheDocument();
    expect(
      screen.queryByTestId('glossary-term-properties')
    ).not.toBeInTheDocument();
    expect(screen.queryByText(/properties-empty/)).not.toBeInTheDocument();
    expect(screen.queryByText('label.property-plural')).not.toBeInTheDocument();

    await user.click(screen.getByTestId('add-property-button'));

    expect(screen.getByTestId('property-name-input')).toBeInTheDocument();
  });

  it('renders nothing for a term with no properties in a version view', () => {
    mockContext.isVersionView = true;
    const { container } = renderProperties({
      ...phoneTerm,
      effectiveProperties: [],
    });

    expect(container).toBeEmptyDOMElement();
  });

  it('allows editing and deleting only the term own definition', () => {
    renderProperties();

    expect(
      screen.getByTestId('edit-property-retentionDays')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('delete-property-retentionDays')
    ).toBeInTheDocument();
    expect(screen.getByTestId('edit-property-steward')).toBeInTheDocument();
    expect(
      screen.queryByTestId('delete-property-steward')
    ).not.toBeInTheDocument();
  });

  it('is read-only without any property permission', () => {
    mockContext.permissions = { ...MOCK_PERMISSIONS, EditAll: false };
    renderProperties();

    expect(row('retentionDays').getByText('365 days')).toBeInTheDocument();
    expect(screen.queryByTestId('add-property-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId(/^edit-property-/)).not.toBeInTheDocument();
    expect(screen.queryByTestId(/^delete-property-/)).not.toBeInTheDocument();
  });

  it('lets EditPropertyValues alone fill values but not declare or delete', () => {
    mockContext.permissions = {
      ...MOCK_PERMISSIONS,
      EditAll: false,
      EditPropertyValues: true,
    } as typeof MOCK_PERMISSIONS;
    renderProperties();

    expect(screen.queryByTestId('add-property-button')).not.toBeInTheDocument();
    expect(screen.getByTestId('edit-property-retentionDays')).toBeVisible();
    expect(screen.getByTestId('edit-property-steward')).toBeVisible();
    expect(screen.queryByTestId(/^delete-property-/)).not.toBeInTheDocument();
  });

  it('lets CreateProperty add a definition without editing values', () => {
    mockContext.permissions = {
      ...MOCK_PERMISSIONS,
      EditAll: false,
      CreateProperty: true,
    } as typeof MOCK_PERMISSIONS;
    renderProperties();

    expect(screen.getByTestId('add-property-button')).toBeInTheDocument();
    expect(
      screen.queryByTestId('edit-property-steward')
    ).not.toBeInTheDocument();
  });

  it('is read-only in version view and on a deleted term', () => {
    mockContext.isVersionView = true;
    const { unmount } = renderProperties();

    expect(screen.queryByTestId('add-property-button')).not.toBeInTheDocument();

    unmount();

    mockContext.isVersionView = false;
    renderProperties({ ...phoneTerm, deleted: true });

    expect(screen.queryByTestId('add-property-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId(/^edit-property-/)).not.toBeInTheDocument();
  });

  it('sets a value for a definition from above without touching definitions', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('edit-property-ownerTeam'));
    await user.type(screen.getByTestId('property-value-input'), 'Risk');
    await user.click(screen.getByTestId('property-save'));

    await waitFor(() =>
      expect(patchGlossaryTerm).toHaveBeenCalledWith('phone-id', [
        { op: 'add', path: '/propertyValues/ownerTeam', value: ['Risk'] },
      ])
    );
  });

  it('adds a property whose name is derived from the label', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('add-property-button'));
    await user.type(screen.getByTestId('property-name-input'), 'Data steward');
    await user.type(screen.getByTestId('property-value-input'), 'Alex');
    await user.click(screen.getByTestId('property-save'));

    await waitFor(() =>
      expect(patchGlossaryTerm).toHaveBeenCalledWith('phone-id', [
        {
          op: 'add',
          path: '/propertyDefinitions/-',
          value: {
            name: 'Data steward',
            displayName: 'Data steward',
            datatype: 'string',
          },
        },
        { op: 'add', path: '/propertyValues/Data steward', value: ['Alex'] },
      ])
    );
  });

  it('refuses a name a property from above already uses without calling the server', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('add-property-button'));
    await user.type(screen.getByTestId('property-name-input'), 'OWNERteam');
    await user.click(screen.getByTestId('property-save'));

    expect(
      await screen.findByText('message.glossary-term-property-name-exists')
    ).toBeInTheDocument();
    expect(patchGlossaryTerm).not.toHaveBeenCalled();
  });

  it('turning required on asks the server how many terms lack a value, then saves on confirm', async () => {
    (getGlossaryPropertyImpact as jest.Mock).mockResolvedValue({
      termsWithValues: 0,
      termsMissingValue: 3,
      termsMissingValueSample: [
        { id: 'a', type: 'glossaryTerm', fullyQualifiedName: 'Data.A' },
      ],
    });
    echoTranslations();
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('edit-property-retentionDays'));
    await user.click(screen.getByTestId('property-required'));
    await user.click(screen.getByTestId('property-save'));

    expect(getGlossaryPropertyImpact).toHaveBeenCalledWith(
      'glossaryTerm',
      'phone-id',
      'retentionDays'
    );
    expect(
      await screen.findByTestId('property-impact-required')
    ).toHaveTextContent(
      'message.glossary-term-property-required-impact{"count":3}'
    );
    expect(patchGlossaryTerm).not.toHaveBeenCalled();

    await user.click(screen.getByTestId('property-impact-confirm'));

    await waitFor(() =>
      expect(patchGlossaryTerm).toHaveBeenCalledWith('phone-id', [
        {
          op: 'test',
          path: '/propertyDefinitions/0/name',
          value: 'retentionDays',
        },
        { op: 'add', path: '/propertyDefinitions/0/required', value: true },
      ])
    );
  });

  it('shows the server message naming the missing required properties when a save is rejected', async () => {
    (patchGlossaryTerm as jest.Mock).mockRejectedValueOnce({
      response: {
        status: 400,
        data: {
          message:
            "Term 'Phone' needs a value for the required properties: steward",
        },
      },
    });
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('edit-property-ownerTeam'));
    await user.type(screen.getByTestId('property-value-input'), 'Risk');
    await user.click(screen.getByTestId('property-save'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledTimes(1));

    expect(
      (showErrorToast as jest.Mock).mock.calls[0][0].response.data.message
    ).toContain('required properties: steward');
    expect(screen.getByTestId('property-save')).toBeInTheDocument();
  });

  it('asks the server what a delete removes below, then deletes behind a name guard', async () => {
    (getGlossaryPropertyImpact as jest.Mock).mockResolvedValue({
      termsWithValues: 2,
      termsWithValuesSample: [
        {
          id: 'a',
          type: 'glossaryTerm',
          fullyQualifiedName: 'Data.Customer.Phone.Mobile',
        },
      ],
    });
    echoTranslations();
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties();

    await user.click(screen.getByTestId('delete-property-retentionDays'));

    expect(getGlossaryPropertyImpact).toHaveBeenCalledWith(
      'glossaryTerm',
      'phone-id',
      'retentionDays'
    );
    expect(
      await screen.findByText(
        'message.glossary-term-property-delete-impact{"count":2,"terms":"Data.Customer.Phone.Mobile"}'
      )
    ).toBeInTheDocument();

    await user.click(screen.getByTestId('confirm-button'));

    await waitFor(() =>
      expect(patchGlossaryTerm).toHaveBeenCalledWith('phone-id', [
        {
          op: 'test',
          path: '/propertyDefinitions/0/name',
          value: 'retentionDays',
        },
        { op: 'remove', path: '/propertyDefinitions/0' },
      ])
    );
  });
});

describe('GlossaryTermProperties on a glossary', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockContext.permissions = MOCK_PERMISSIONS;
    mockContext.isVersionView = false;
    (getGlossariesById as jest.Mock).mockResolvedValue({
      propertyDefinitions: [steward, retention],
    });
  });

  it('renders nothing when the glossary has no definitions and the user cannot create one', () => {
    mockContext.permissions = { ...MOCK_PERMISSIONS, EditAll: false };
    const { container } = renderProperties(
      { ...salesGlossary, propertyDefinitions: [] },
      'glossary'
    );

    expect(container).toBeEmptyDOMElement();
    expect(screen.queryByText(/propert/i)).not.toBeInTheDocument();
    expect(screen.queryByTestId('glossary-properties')).not.toBeInTheDocument();
  });

  it('shows only an add action when the glossary has no definitions and the user can create one', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties({ ...salesGlossary, propertyDefinitions: [] }, 'glossary');

    expect(screen.getByTestId('add-property-button')).toBeInTheDocument();
    expect(screen.queryByTestId('glossary-properties')).not.toBeInTheDocument();
    expect(screen.queryByText(/properties-empty/)).not.toBeInTheDocument();
    expect(screen.queryByText('label.property-plural')).not.toBeInTheDocument();

    await user.click(screen.getByTestId('add-property-button'));

    expect(screen.getByTestId('property-name-input')).toBeInTheDocument();
  });

  it('lists definitions with no value or source columns', () => {
    renderProperties(salesGlossary, 'glossary');

    expect(row('steward').getByText('Steward')).toBeInTheDocument();
    expect(row('steward').getByText('label.text')).toBeInTheDocument();
    expect(screen.queryByText('label.source')).not.toBeInTheDocument();
    expect(screen.queryByText('365 days')).not.toBeInTheDocument();
  });

  it('declares a definition without a value or an apply-to-child-terms switch', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties(salesGlossary, 'glossary');

    await user.click(screen.getByTestId('add-property-button'));

    expect(
      screen.queryByTestId('property-value-input')
    ).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('property-inheritable')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('property-required')).toBeInTheDocument();

    await user.type(screen.getByTestId('property-name-input'), 'Region');
    await user.click(screen.getByTestId('property-save'));

    await waitFor(() =>
      expect(patchGlossaries).toHaveBeenCalledWith('sales-id', [
        {
          op: 'add',
          path: '/propertyDefinitions/-',
          value: { name: 'Region', displayName: 'Region', datatype: 'string' },
        },
      ])
    );
    await waitFor(() =>
      expect(getGlossariesById).toHaveBeenCalledWith('sales-id', {
        fields: 'propertyDefinitions',
      })
    );
  });

  it('reads the delete impact from the glossary endpoint', async () => {
    (getGlossaryPropertyImpact as jest.Mock).mockResolvedValue({
      termsWithValues: 0,
    });
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties(salesGlossary, 'glossary');

    await user.click(screen.getByTestId('delete-property-steward'));

    await waitFor(() =>
      expect(getGlossaryPropertyImpact).toHaveBeenCalledWith(
        'glossary',
        'sales-id',
        'steward'
      )
    );
  });

  it('offers no edit action to a user who can only edit property values', () => {
    mockContext.permissions = {
      ...MOCK_PERMISSIONS,
      EditAll: false,
      EditPropertyValues: true,
    } as typeof MOCK_PERMISSIONS;
    renderProperties(salesGlossary, 'glossary');

    expect(screen.getByTestId('glossary-properties')).toBeInTheDocument();
    expect(screen.queryByTestId(/^edit-property-/)).not.toBeInTheDocument();
  });

  it('words the delete impact in terms of the glossary, not child terms', async () => {
    (getGlossaryPropertyImpact as jest.Mock).mockResolvedValue({
      termsWithValues: 2,
      termsWithValuesSample: [{ id: 'a', type: 'glossaryTerm', name: 'Phone' }],
    });
    echoTranslations();
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    renderProperties(salesGlossary, 'glossary');

    await user.click(screen.getByTestId('delete-property-steward'));

    expect(
      await screen.findByText(
        'message.glossary-term-property-delete-impact-glossary{"count":2,"terms":"Phone"}'
      )
    ).toBeInTheDocument();
  });

  it('hides every action from a viewer without property permissions', () => {
    mockContext.permissions = { ...MOCK_PERMISSIONS, EditAll: false };
    renderProperties(salesGlossary, 'glossary');

    expect(screen.queryByTestId('add-property-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId(/^edit-property-/)).not.toBeInTheDocument();
    expect(screen.queryByTestId(/^delete-property-/)).not.toBeInTheDocument();
  });
});
