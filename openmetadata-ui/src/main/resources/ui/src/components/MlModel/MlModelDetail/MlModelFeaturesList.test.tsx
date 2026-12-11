/*
 *  Copyright 2022 Collate.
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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ENTITY_PERMISSIONS } from '../../../mocks/Permissions.mock';
import MlModelFeaturesList from './MlModelFeaturesList';

const mockData = {
  id: 'b2374223-3725-4b05-abe7-d51566e5c317',
  name: 'eta_predictions',
  fullyQualifiedName: 'eta_predictions',
  displayName: 'ETA Predictions',
  description: 'ETA Predictions Model',
  algorithm: 'Neural Network',
  mlFeatures: [
    {
      name: 'sales',
      dataType: 'numerical',
      description: 'Sales amount',
      fullyQualifiedName: 'eta_predictions.sales',
      featureSources: [
        {
          name: 'gross_sales',
          dataType: 'integer',
          fullyQualifiedName: 'null.gross_sales',
          dataSource: {
            id: '848ab847-6346-45d4-b8ee-838f72cf80af',
            type: 'table',
            name: 'sample_data.ecommerce_db.shopify.fact_sale',
            description:
              'The fact table captures the value of products sold or returned.',
            href: 'http://localhost:8585/api/v1/tables/848ab847-6346-45d4-b8ee-838f72cf80af',
          },
        },
      ],
    },
    {
      name: 'persona',
      dataType: 'categorical',
      description: 'type of buyer',
      fullyQualifiedName: 'eta_predictions.persona',
      featureSources: [
        {
          name: 'membership',
          dataType: 'string',
          fullyQualifiedName: 'null.membership',
          dataSource: {
            id: '682eeaf6-87b1-4cd1-8373-8720ca180932',
            type: 'table',
            name: 'sample_data.ecommerce_db.shopify.raw_customer',
            description:
              'This is a raw customers table as represented in our online DB. This contains personal.',
            href: 'http://localhost:8585/api/v1/tables/682eeaf6-87b1-4cd1-8373-8720ca180932',
          },
        },
        {
          name: 'platform',
          dataType: 'string',
          fullyQualifiedName: 'null.platform',
          dataSource: {
            id: '682eeaf6-87b1-4cd1-8373-8720ca180932',
            type: 'table',
            name: 'sample_data.ecommerce_db.shopify.raw_customer',
            description:
              'This is a raw customers table as represented in our online DB.',
            href: 'http://localhost:8585/api/v1/tables/682eeaf6-87b1-4cd1-8373-8720ca180932',
          },
        },
      ],
      featureAlgorithm: 'PCA',
    },
  ],
  mlHyperParameters: [
    {
      name: 'regularisation',
      value: '0.5',
    },
    {
      name: 'random',
      value: 'hello',
    },
  ],
  target: 'ETA_time',
  dashboard: {
    id: '3c20648f-373d-4ce4-8678-8058f06c6969',
    type: 'dashboard',
    name: 'eta_predictions_performance',
    fullyQualifiedName: 'sample_superset.eta_predictions_performance',
    description: '',
    displayName: 'ETA Predictions Performance',
    deleted: false,
    href: 'http://localhost:8585/api/v1/dashboards/3c20648f-373d-4ce4-8678-8058f06c6969',
  },
  mlStore: {
    storage: 's3://path-to-pickle',
    imageRepository: 'https://docker.hub.com/image',
  },
  server: 'http://my-server.ai',
  href: 'http://localhost:8585/api/v1/mlmodels/b2374223-3725-4b05-abe7-d51566e5c317',
  followers: [],
  tags: [],
  version: 0.1,
  updatedAt: 1653370236642,
  updatedBy: 'anonymous',
  deleted: false,
};

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockReturnValue('entityName'),
}));

jest.mock('../../common/RichTextEditor/RichTextEditorPreviewerV1', () => {
  return jest.fn().mockReturnValue(<p>RichTextEditorPreviewer</p>);
});

jest.mock('../../Database/TableTags/TableTags.component', () =>
  jest.fn(({ hasTagEditAccess, isReadOnly, type }) => (
    <p data-testid={`table-tags-${type.toLowerCase()}`}>
      {hasTagEditAccess && !isReadOnly ? 'editable' : 'readonly'}
    </p>
  ))
);

jest.mock('../../Database/TableDescription/TableDescription.component', () =>
  jest.fn(({ hasEditPermission }) => (
    <p data-testid="table-description">
      {hasEditPermission ? 'editable' : 'readonly'}
    </p>
  ))
);

jest.mock(
  '../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor',
  () => ({
    ModalWithMarkdownEditor: jest
      .fn()
      .mockReturnValue(<p> ModalWithMarkdownEditor</p>),
  })
);

const mockHandleFeaturesUpdate = jest.fn();

// Mutable so individual tests can override `permissions` (explicit-deny-wins regression
// coverage for the getDerivedPermissionFlags conversion, Task 8 Batch 10) without a fresh
// jest.mock factory per test — APIEndpointSchema.test.tsx precedent.
const mockUseGenericContextResult = {
  data: mockData,
  permissions: {} as OperationPermission,
  onUpdate: mockHandleFeaturesUpdate,
  setDisplayedColumns: jest.fn(),
};

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest
    .fn()
    .mockImplementation(() => mockUseGenericContextResult),
}));

describe('Test MlModel feature list', () => {
  beforeEach(() => {
    mockUseGenericContextResult.data = mockData;
    mockUseGenericContextResult.permissions = {} as OperationPermission;
  });

  it('Should render MlModel feature list component', async () => {
    render(<MlModelFeaturesList />, {
      wrapper: MemoryRouter,
    });

    const featureList = await screen.findByTestId('feature-list');

    expect(featureList).toBeInTheDocument();
  });

  it('Should render proper feature cards', async () => {
    render(<MlModelFeaturesList />, {
      wrapper: MemoryRouter,
    });

    const featureList = await screen.findByTestId('feature-list');
    const salesFeatureCard = await screen.findByTestId('feature-card-sales');
    const personaFeatureCard = await screen.findByTestId(
      'feature-card-persona'
    );

    expect(featureList).toBeInTheDocument();
    expect(salesFeatureCard).toBeInTheDocument();
    expect(personaFeatureCard).toBeInTheDocument();
  });

  // Regression coverage for the getDerivedPermissionFlags conversion: an explicit
  // per-field deny must win over a bare EditAll grant (explicit-deny-wins) — the old
  // raw `EditX || EditAll` OR let EditAll grant unconditionally.
  // The Glossary-source TableTags is gated by `canEditGlossaryTerms` (EditGlossaryTerms)
  // and the Classification-source TableTags by `canEditTags` (EditTags), matching the
  // backend's `JsonPatchUtils.mapTagToOperation` (Classification→EDIT_TAGS,
  // Glossary→EDIT_GLOSSARY_TERMS) and all other dual-row TableTags call sites.

  it('denies glossary-source tag edit when EditGlossaryTerms is explicitly false, even with EditAll true', async () => {
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditGlossaryTerms: false,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const glossaryTags = await screen.findAllByTestId('table-tags-glossary');

    expect(glossaryTags[0]).toHaveTextContent('readonly');
  });

  it('grants glossary-source tag edit via EditAll when EditGlossaryTerms is not present', async () => {
    mockUseGenericContextResult.permissions = {
      EditAll: true,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const glossaryTags = await screen.findAllByTestId('table-tags-glossary');

    expect(glossaryTags[0]).toHaveTextContent('editable');
  });

  it('denies classification-source tag edit when EditTags is explicitly false, even with EditAll true', async () => {
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditTags: false,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const classificationTags = await screen.findAllByTestId(
      'table-tags-classification'
    );

    expect(classificationTags[0]).toHaveTextContent('readonly');
  });

  it('grants classification-source tag edit via EditAll when EditTags is not present', async () => {
    mockUseGenericContextResult.permissions = {
      EditAll: true,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const classificationTags = await screen.findAllByTestId(
      'table-tags-classification'
    );

    expect(classificationTags[0]).toHaveTextContent('editable');
  });

  // Cross-wiring regression: proves the two rows are gated by the operation that matches
  // their tag source (not the swapped one). These fail on the pre-fix wiring, where the
  // Glossary row was gated by EditTags and the Classification row by EditGlossaryTerms.

  it('does not deny glossary-source tag edit when only EditTags is false (glossary is gated by EditGlossaryTerms, not EditTags)', async () => {
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditTags: false,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const glossaryTags = await screen.findAllByTestId('table-tags-glossary');

    expect(glossaryTags[0]).toHaveTextContent('editable');
  });

  it('does not deny classification-source tag edit when only EditGlossaryTerms is false (classification is gated by EditTags, not EditGlossaryTerms)', async () => {
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditGlossaryTerms: false,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const classificationTags = await screen.findAllByTestId(
      'table-tags-classification'
    );

    expect(classificationTags[0]).toHaveTextContent('editable');
  });

  it('denies both glossary and classification tag edit when the entity is soft-deleted (isReadOnly)', async () => {
    mockUseGenericContextResult.data = { ...mockData, deleted: true };
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditGlossaryTerms: true,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const glossaryTags = await screen.findAllByTestId('table-tags-glossary');
    const classificationTags = await screen.findAllByTestId(
      'table-tags-classification'
    );

    expect(glossaryTags[0]).toHaveTextContent('readonly');
    expect(classificationTags[0]).toHaveTextContent('readonly');
  });

  it('denies description edit when EditDescription is explicitly false, even with EditAll true', async () => {
    mockUseGenericContextResult.permissions = {
      ...ENTITY_PERMISSIONS,
      EditDescription: false,
    } as OperationPermission;

    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    const descriptions = await screen.findAllByTestId('table-description');

    expect(descriptions[0]).toHaveTextContent('readonly');
  });
});

describe('MlModel feature search', () => {
  const searchFor = (value: string) =>
    fireEvent.change(screen.getByTestId('searchbar'), { target: { value } });

  beforeEach(() => {
    jest.clearAllMocks();
    mockUseGenericContextResult.data = mockData;
    mockUseGenericContextResult.permissions = ENTITY_PERMISSIONS;
  });

  it('shows only the features that match and highlights the match', async () => {
    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    expect(screen.getByTestId('feature-card-sales')).toBeInTheDocument();

    searchFor('categ');

    await waitFor(() =>
      expect(screen.queryByTestId('feature-card-sales')).not.toBeInTheDocument()
    );

    const personaCard = screen.getByTestId('feature-card-persona');

    expect(personaCard.querySelector('.text-highlighter')).toHaveTextContent(
      'categ'
    );
    expect(
      mockUseGenericContextResult.setDisplayedColumns
    ).toHaveBeenLastCalledWith([expect.objectContaining({ name: 'persona' })]);
  });

  it('shows the no-results placeholder and keeps the search when nothing matches', async () => {
    render(<MlModelFeaturesList />, { wrapper: MemoryRouter });

    searchFor('no-such-feature');

    expect(
      await screen.findByTestId('search-error-placeholder')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('feature-card-sales')).not.toBeInTheDocument();
    expect(screen.getByTestId('searchbar')).toHaveValue('no-such-feature');
  });
});
