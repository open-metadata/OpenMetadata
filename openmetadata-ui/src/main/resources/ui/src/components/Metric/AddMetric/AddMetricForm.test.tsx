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
import { render, renderHook, screen } from '@testing-library/react';
import { useForm } from 'react-hook-form';
import AddMetricForm, { METRIC_FORM_DEFAULTS } from './AddMetricForm';
import { MetricFormValues } from './AddMetricForm.types';
import { MetricIntakeFormState } from './useMetricIntakeForm';

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  getField: (field: {
    id: string;
    props?: { entityLabel?: string; isLoading?: boolean };
  }) => (
    <div
      data-entity-label={field.props?.entityLabel}
      data-loading={String(Boolean(field.props?.isLoading))}
      data-testid={field.id}
    />
  ),
}));

jest.mock('../../Domain/AddDomainForm/AddDomainFormExtensionFields', () =>
  jest.fn(() => null)
);

const mockPicker = (isFetching: boolean) => ({
  isFetching,
  onFocus: jest.fn(),
  onSearchChange: jest.fn(),
  options: [],
});
let mockMetricPickerFetching = false;

jest.mock('../../Glossary/hooks/useEntityReferenceOptions', () => ({
  ...jest.requireActual('../../Glossary/hooks/useEntityReferenceOptions'),
  useDomainOptions: () => mockPicker(false),
  useUserTeamOptions: () => mockPicker(false),
}));

jest.mock('./useMetricOptions', () => ({
  useMetricOptions: () => mockPicker(mockMetricPickerFetching),
}));

const intake: MetricIntakeFormState = {
  customProperties: [],
  extensionFormFields: [],
  isError: false,
  isLoaded: true,
  requiredNativeFields: new Map(),
  retry: jest.fn(),
};

const renderForm = () => {
  const { result } = renderHook(() =>
    useForm<MetricFormValues>({ defaultValues: METRIC_FORM_DEFAULTS })
  );

  render(
    <AddMetricForm form={result.current} intake={intake} onSubmit={jest.fn()} />
  );
};

describe('AddMetricForm', () => {
  beforeEach(() => {
    mockMetricPickerFetching = false;
  });

  it('labels each async picker with the entity it searches', () => {
    renderForm();

    expect(screen.getByTestId('root/owners')).toHaveAttribute(
      'data-entity-label',
      'label.owner-plural'
    );
    expect(screen.getByTestId('root/reviewers')).toHaveAttribute(
      'data-entity-label',
      'label.reviewer-plural'
    );
    expect(screen.getByTestId('root/domains')).toHaveAttribute(
      'data-entity-label',
      'label.domain-plural'
    );
    expect(screen.getByTestId('root/parentMetric')).toHaveAttribute(
      'data-entity-label',
      'label.metric-plural'
    );
    expect(screen.getByTestId('root/relatedMetrics')).toHaveAttribute(
      'data-entity-label',
      'label.metric-plural'
    );
  });

  it('shows loading in the metric pickers while their search runs, not in the others', () => {
    mockMetricPickerFetching = true;

    renderForm();

    expect(screen.getByTestId('root/parentMetric')).toHaveAttribute(
      'data-loading',
      'true'
    );
    expect(screen.getByTestId('root/relatedMetrics')).toHaveAttribute(
      'data-loading',
      'true'
    );
    expect(screen.getByTestId('root/owners')).toHaveAttribute(
      'data-loading',
      'false'
    );
  });
});
