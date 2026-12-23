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

import { FieldProps, Registry } from '@rjsf/utils';
import { fireEvent, render, screen } from '@testing-library/react';
import {
  ProfileSampleConfig,
  ProfileSampleType,
  SampleConfigType,
  SamplingMethodType,
} from '../../../../../generated/metadataIngestion/databaseServiceProfilerPipeline';
import ProfileSampleConfigField from './ProfileSampleConfigField';

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Plus: () => null,
  Trash01: () => null,
}));

jest.mock('@openmetadata/ui-core-components', () => {
  const CardHeader = ({
    title,
    extra,
  }: {
    title?: React.ReactNode;
    extra?: React.ReactNode;
  }) => (
    <div>
      <span>{title}</span>
      {extra}
    </div>
  );
  const CardContent = ({ children }: { children?: React.ReactNode }) => (
    <div>{children}</div>
  );
  const CardMock = Object.assign(
    ({
      children,
      className,
    }: {
      children?: React.ReactNode;
      className?: string;
    }) => <div className={className}>{children}</div>,
    { Content: CardContent, Header: CardHeader }
  );

  const GridItem = ({ children }: { children?: React.ReactNode }) => (
    <div>{children}</div>
  );
  const GridMock = Object.assign(
    ({
      children,
      className,
    }: {
      children?: React.ReactNode;
      className?: string;
    }) => <div className={className}>{children}</div>,
    { Item: GridItem }
  );

  const SelectItem = ({ children }: { children?: React.ReactNode }) => (
    <div>{children}</div>
  );
  const SelectMock = Object.assign(
    ({ 'data-testid': testId }: { 'data-testid'?: string }) => (
      <div data-testid={testId} />
    ),
    { Item: SelectItem }
  );

  return {
    Button: ({
      children,
      onClick,
      'data-testid': testId,
    }: {
      children?: React.ReactNode;
      onClick?: () => void;
      'data-testid'?: string;
      iconLeading?: React.ComponentType;
      color?: string;
      size?: string;
    }) => (
      <button data-testid={testId} onClick={onClick}>
        {children}
      </button>
    ),
    ButtonUtility: ({
      onClick,
      tooltip,
      'data-testid': testId,
    }: {
      onClick?: () => void;
      tooltip?: string;
      'data-testid'?: string;
    }) => (
      <button aria-label={tooltip} data-testid={testId} onClick={onClick} />
    ),
    Card: CardMock,
    Grid: GridMock,
    Input: ({
      'data-testid': testId,
      value,
      onBlur,
      onChange,
      type,
    }: {
      'data-testid'?: string;
      value?: string;
      onBlur?: () => void;
      onChange?: (value: string) => void;
      type?: string;
      className?: string;
    }) => (
      <input
        aria-label={testId}
        data-testid={testId}
        type={type}
        value={value}
        onBlur={onBlur}
        onChange={(e) => onChange?.(e.target.value)}
      />
    ),
    Select: SelectMock,
    Toggle: jest.requireActual('@openmetadata/ui-core-components').Toggle,
    Typography: ({
      children,
      className,
    }: {
      children?: React.ReactNode;
      size?: string;
      weight?: string;
      className?: string;
      as?: React.ElementType;
    }) => <span className={className}>{children}</span>,
  };
});

const mockOnChange = jest.fn();

const baseFieldProps: FieldProps<ProfileSampleConfig> = {
  autofocus: false,
  disabled: false,
  formData: undefined,
  hideError: undefined,
  id: 'root/profileSampleConfig',
  name: 'profileSampleConfig',
  fieldPathId: { $id: 'root/profileSampleConfig', path: ['profileSampleConfig'] },
  schema: { type: 'object', title: 'Profile Sample Config' },
  uiSchema: {},
  readonly: false,
  required: false,
  rawErrors: undefined,
  onChange: mockOnChange,
  onBlur: jest.fn(),
  onFocus: jest.fn(),
  registry: {} as Registry,
};

const staticFormData: ProfileSampleConfig = {
  sampleConfigType: SampleConfigType.Static,
  config: {
    profileSample: 80,
    profileSampleType: ProfileSampleType.Percentage,
    samplingMethodType: SamplingMethodType.Bernoulli,
  },
};

const dynamicFormData: ProfileSampleConfig = {
  sampleConfigType: SampleConfigType.Dynamic,
  config: {
    smartSampling: false,
    thresholds: [
      {
        rowCountThreshold: 1000000,
        profileSample: 10,
        profileSampleType: ProfileSampleType.Percentage,
        samplingMethodType: SamplingMethodType.Bernoulli,
      },
    ],
  },
};

describe('ProfileSampleConfigField', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  describe('Default (STATIC) rendering', () => {
    it('renders the sample-config-type selector', () => {
      render(<ProfileSampleConfigField {...baseFieldProps} />);

      expect(
        screen.getByTestId('sample-config-type-select')
      ).toBeInTheDocument();
      expect(screen.getByText('label.sample-config-type')).toBeInTheDocument();
    });

    it('shows static config fields when sampleConfigType is STATIC', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      expect(screen.getByTestId('profile-sample-input')).toBeInTheDocument();
      expect(
        screen.getByTestId('profile-sample-type-select')
      ).toBeInTheDocument();
      expect(
        screen.getByTestId('sampling-method-type-select')
      ).toBeInTheDocument();
    });

    it('shows dynamic smart sampling by default when no formData is provided', () => {
      render(<ProfileSampleConfigField {...baseFieldProps} />);

      expect(screen.getByTestId('smart-sampling-toggle')).toBeInTheDocument();
      expect(
        screen.queryByTestId('profile-sample-input')
      ).not.toBeInTheDocument();
    });

    it('does not show dynamic threshold section in STATIC mode', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      expect(screen.queryByTestId('add-threshold-btn')).not.toBeInTheDocument();
      expect(
        screen.queryByText('label.threshold-plural')
      ).not.toBeInTheDocument();
    });

    it('displays the profile-sample input', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      expect(screen.getByTestId('profile-sample-input')).toBeInTheDocument();
    });
  });

  describe('DYNAMIC mode rendering', () => {
    it('shows the thresholds section when sampleConfigType is DYNAMIC', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(screen.getByText('label.threshold-plural')).toBeInTheDocument();
      expect(screen.getByTestId('add-threshold-btn')).toBeInTheDocument();
    });

    it('does not show static config fields in DYNAMIC mode', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(
        screen.queryByTestId('profile-sample-input')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('profile-sample-type-select')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('sampling-method-type-select')
      ).not.toBeInTheDocument();
    });

    it('renders a threshold card for each threshold in formData', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(screen.getByText('label.threshold 1')).toBeInTheDocument();
      expect(screen.getByTestId('row-count-threshold-0')).toBeInTheDocument();
      expect(screen.getByTestId('profile-sample-0')).toBeInTheDocument();
      expect(screen.getByTestId('profile-sample-type-0')).toBeInTheDocument();
      expect(screen.getByTestId('sampling-method-type-0')).toBeInTheDocument();
    });

    it('renders multiple threshold cards when multiple thresholds exist', () => {
      const multiThresholdData: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [
            { rowCountThreshold: 1000000, profileSample: 10 },
            { rowCountThreshold: 500000, profileSample: 20 },
          ],
        },
      };

      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={multiThresholdData}
        />
      );

      expect(screen.getByText('label.threshold 1')).toBeInTheDocument();
      expect(screen.getByText('label.threshold 2')).toBeInTheDocument();
      expect(screen.getByTestId('row-count-threshold-0')).toBeInTheDocument();
      expect(screen.getByTestId('row-count-threshold-1')).toBeInTheDocument();
    });

    it('renders the remove button for each threshold', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(screen.getByTestId('remove-threshold-0')).toBeInTheDocument();
    });

    it('shows empty threshold list with only the add button when thresholds array is empty', () => {
      const emptyDynamic: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Dynamic,
        config: { smartSampling: false, thresholds: [] },
      };

      render(
        <ProfileSampleConfigField {...baseFieldProps} formData={emptyDynamic} />
      );

      expect(
        screen.queryByTestId('row-count-threshold-0')
      ).not.toBeInTheDocument();
      expect(screen.getByTestId('add-threshold-btn')).toBeInTheDocument();
    });
  });

  describe('Add threshold interaction', () => {
    it('calls onChange with a new default threshold when add button is clicked', () => {
      const emptyDynamic: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Dynamic,
        config: { smartSampling: false, thresholds: [] },
      };

      render(
        <ProfileSampleConfigField {...baseFieldProps} formData={emptyDynamic} />
      );

      fireEvent.click(screen.getByTestId('add-threshold-btn'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [{ rowCountThreshold: 1, profileSample: 100 }],
        },
      }, ['profileSampleConfig']);
    });

    it('appends a new threshold to existing thresholds when add is clicked', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      fireEvent.click(screen.getByTestId('add-threshold-btn'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [
            {
              rowCountThreshold: 1000000,
              profileSample: 10,
              profileSampleType: ProfileSampleType.Percentage,
              samplingMethodType: SamplingMethodType.Bernoulli,
            },
            { rowCountThreshold: 1, profileSample: 100 },
          ],
        },
      }, ['profileSampleConfig']);
    });
  });

  describe('Remove threshold interaction', () => {
    it('calls onChange with the threshold removed when remove button is clicked', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      fireEvent.click(screen.getByTestId('remove-threshold-0'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: { smartSampling: false, thresholds: [] },
      }, ['profileSampleConfig']);
    });

    it('removes the correct threshold when one of many is deleted', () => {
      const multiThresholdData: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [
            { rowCountThreshold: 1000000, profileSample: 10 },
            { rowCountThreshold: 500000, profileSample: 20 },
          ],
        },
      };

      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={multiThresholdData}
        />
      );

      fireEvent.click(screen.getByTestId('remove-threshold-0'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [{ rowCountThreshold: 500000, profileSample: 20 }],
        },
      }, ['profileSampleConfig']);
    });
  });

  describe('Config type rendering', () => {
    it('shows static fields when formData has STATIC type', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      expect(screen.getByTestId('profile-sample-input')).toBeInTheDocument();
      expect(screen.queryByTestId('add-threshold-btn')).not.toBeInTheDocument();
    });

    it('shows dynamic fields when formData has DYNAMIC type', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(screen.getByTestId('add-threshold-btn')).toBeInTheDocument();
      expect(
        screen.queryByTestId('profile-sample-input')
      ).not.toBeInTheDocument();
    });
  });

  describe('Cross-discriminator field leakage', () => {
    it('drops Dynamic-only keys when sampleConfigType is STATIC', () => {
      const polluted: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Static,
        config: {
          smartSampling: true,
          thresholds: [],
          profileSample: 10,
        },
      };

      render(
        <ProfileSampleConfigField {...baseFieldProps} formData={polluted} />
      );

      fireEvent.change(screen.getByTestId('profile-sample-input'), {
        target: { value: '25' },
      });

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Static,
        config: { profileSample: 25 },
      }, ['profileSampleConfig']);
    });

    it('drops Static-only keys when sampleConfigType is DYNAMIC', () => {
      const polluted: ProfileSampleConfig = {
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [],
          profileSample: 10,
          profileSampleType: ProfileSampleType.Percentage,
        } as ProfileSampleConfig['config'],
      };

      render(
        <ProfileSampleConfigField {...baseFieldProps} formData={polluted} />
      );

      fireEvent.click(screen.getByTestId('add-threshold-btn'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [{ rowCountThreshold: 1, profileSample: 100 }],
        },
      }, ['profileSampleConfig']);
    });
  });

  // Ingestion treats a 0 sample as "no sampling" and scans the full table.
  describe('Minimum profile sample', () => {
    it('raises a static profile sample below 1 to 1 on blur', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={{
            sampleConfigType: SampleConfigType.Static,
            config: { ...staticFormData.config, profileSample: 0 },
          }}
        />
      );

      fireEvent.blur(screen.getByTestId('profile-sample-input'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Static,
        config: { ...staticFormData.config, profileSample: 1 },
      }, ['profileSampleConfig']);
    });

    it('raises a threshold profile sample below 1 to 1 on blur', () => {
      const threshold = dynamicFormData.config?.thresholds?.[0];
      if (!threshold) {
        throw new Error('Missing dynamic sampling threshold fixture');
      }
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={{
            sampleConfigType: SampleConfigType.Dynamic,
            config: {
              smartSampling: false,
              thresholds: [{ ...threshold, profileSample: 0 }],
            },
          }}
        />
      );

      fireEvent.blur(screen.getByTestId('profile-sample-0'));

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [{ ...threshold, profileSample: 1 }],
        },
      }, ['profileSampleConfig']);
    });

    it('does not clamp while typing so a cleared threshold can be retyped', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      fireEvent.change(screen.getByTestId('profile-sample-0'), {
        target: { value: '' },
      });

      expect(mockOnChange).toHaveBeenCalledWith({
        sampleConfigType: SampleConfigType.Dynamic,
        config: {
          smartSampling: false,
          thresholds: [
            { ...dynamicFormData.config?.thresholds?.[0], profileSample: 0 },
          ],
        },
      }, ['profileSampleConfig']);
    });

    it('does not rewrite a valid sample on blur', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      fireEvent.blur(screen.getByTestId('profile-sample-input'));

      expect(mockOnChange).not.toHaveBeenCalled();
    });

    it('renders a stored 0 sample as-is without rewriting it', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={{
            sampleConfigType: SampleConfigType.Static,
            config: { profileSample: 0 },
          }}
        />
      );

      expect(screen.getByTestId('profile-sample-input')).toHaveValue(0);
      expect(mockOnChange).not.toHaveBeenCalled();
    });
  });

  describe('Label rendering', () => {
    it('renders all field labels in STATIC mode', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={staticFormData}
        />
      );

      expect(screen.getByText('label.profile-sample')).toBeInTheDocument();
      expect(screen.getByText('label.profile-sample-type')).toBeInTheDocument();
      expect(
        screen.getByText('label.sampling-method-type')
      ).toBeInTheDocument();
    });

    it('renders all field labels in DYNAMIC threshold card', () => {
      render(
        <ProfileSampleConfigField
          {...baseFieldProps}
          formData={dynamicFormData}
        />
      );

      expect(screen.getByText('label.row-count-threshold')).toBeInTheDocument();
      expect(screen.getByText('label.profile-sample')).toBeInTheDocument();
      expect(screen.getByText('label.profile-sample-type')).toBeInTheDocument();
      expect(
        screen.getByText('label.sampling-method-type')
      ).toBeInTheDocument();
    });
  });
});
