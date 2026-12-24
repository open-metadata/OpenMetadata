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

import {
  Button,
  ButtonUtility,
  Card,
  Grid,
  Input,
  Select,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, Trash01 } from '@openmetadata/ui-core-components/icons';
import { FieldProps } from '@rjsf/utils';
import { isNil } from 'lodash';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { MIN_PROFILE_SAMPLE } from '../../../../../constants/profiler.constant';
import {
  ICSamplingConfig,
  ProfileSampleConfig,
  ProfileSampleType,
  SampleConfigType,
  SamplingMethodType,
  Threshold,
} from '../../../../../generated/metadataIngestion/databaseServiceProfilerPipeline';
import { pickConfigForType } from '../../../../../utils/ProfileSampleConfigUtils';

const DEFAULT_THRESHOLD: Threshold = {
  rowCountThreshold: 1,
  profileSample: 100,
};

const SAMPLING_METHOD_TYPE_OPTIONS = [
  { id: SamplingMethodType.Bernoulli, label: 'BERNOULLI' },
  { id: SamplingMethodType.System, label: 'SYSTEM' },
];

interface SampleTypeOption {
  id: string;
  label: string;
}

interface StaticSampleConfigProps {
  config: ICSamplingConfig;
  profileSampleTypeOptions: SampleTypeOption[];
  onFieldChange: (
    field: keyof ICSamplingConfig,
    value: ICSamplingConfig[keyof ICSamplingConfig]
  ) => void;
}

const StaticSampleConfig = ({
  config,
  profileSampleTypeOptions,
  onFieldChange,
}: StaticSampleConfigProps) => {
  const { t } = useTranslation();

  return (
    <Grid className="m-t-sm" colGap="4" rowGap="2">
      <Grid.Item span={12}>
        <div className="tw:flex tw:flex-col tw:gap-1">
          <Typography size="text-sm">{t('label.profile-sample')}</Typography>
          <Input
            aria-label={t('label.profile-sample')}
            className="w-full"
            data-testid="profile-sample-input"
            type="number"
            value={config.profileSample?.toString() ?? ''}
            onBlur={() => {
              if (
                !isNil(config.profileSample) &&
                config.profileSample < MIN_PROFILE_SAMPLE
              ) {
                onFieldChange('profileSample', MIN_PROFILE_SAMPLE);
              }
            }}
            onChange={(value) =>
              onFieldChange(
                'profileSample',
                value !== '' ? Number(value) : undefined
              )
            }
          />
        </div>
      </Grid.Item>
      <Grid.Item span={12}>
        <div className="tw:flex tw:flex-col tw:gap-1">
          <Typography size="text-sm">
            {t('label.profile-sample-type')}
          </Typography>
          <Select
            aria-label={t('label.profile-sample-type')}
            className="w-full"
            data-testid="profile-sample-type-select"
            fontSize="sm"
            items={profileSampleTypeOptions}
            value={config.profileSampleType ?? null}
            onChange={(value) =>
              onFieldChange('profileSampleType', value as ProfileSampleType)
            }>
            {(item) => (
              <Select.Item id={item.id} key={item.id} label={item.label} />
            )}
          </Select>
        </div>
      </Grid.Item>
      <Grid.Item span={12}>
        <div className="tw:flex tw:flex-col tw:gap-1">
          <Typography size="text-sm">
            {t('label.sampling-method-type')}
          </Typography>
          <Select
            aria-label={t('label.sampling-method-type')}
            className="w-full"
            data-testid="sampling-method-type-select"
            fontSize="sm"
            items={SAMPLING_METHOD_TYPE_OPTIONS}
            value={config.samplingMethodType ?? null}
            onChange={(value) =>
              onFieldChange('samplingMethodType', value as SamplingMethodType)
            }>
            {(item) => (
              <Select.Item id={item.id} key={item.id} label={item.label} />
            )}
          </Select>
        </div>
      </Grid.Item>
    </Grid>
  );
};

interface DynamicSampleConfigProps {
  config: ICSamplingConfig;
  sampleConfigType: SampleConfigType;
  profileSampleTypeOptions: SampleTypeOption[];
  onChange: (value: ProfileSampleConfig) => void;
  onThresholdChange: (
    index: number,
    field: keyof Threshold,
    value: Threshold[keyof Threshold]
  ) => void;
  onAddThreshold: () => void;
  onRemoveThreshold: (index: number) => void;
}

const DynamicSampleConfig = ({
  config,
  sampleConfigType,
  profileSampleTypeOptions,
  onChange,
  onThresholdChange,
  onAddThreshold,
  onRemoveThreshold,
}: DynamicSampleConfigProps) => {
  const { t } = useTranslation();

  return (
    <div className="m-t-sm">
      <div className="tw:mt-4">
        <div className="flex items-center gap-2">
          <Toggle
            aria-label={t('label.smart-sampling')}
            data-testid="smart-sampling-toggle"
            isSelected={config.smartSampling ?? true}
            size="sm"
            onChange={(isSelected) =>
              onChange({
                sampleConfigType,
                config: { ...config, smartSampling: isSelected },
              })
            }
          />
          {/* eslint-disable-next-line jsx-a11y/label-has-for -- Switch above has its own aria-label */}
          <label>{t('label.smart-sampling')}</label>
          <Typography className="tw:text-tertiary" size="text-sm">
            ({t('message.smart-sampling-hint')})
          </Typography>
        </div>
      </div>
      {!(config.smartSampling ?? true) && (
        <>
          <Typography
            className="m-b-xs m-t-sm tw:block"
            size="text-sm"
            weight="medium">
            {t('label.threshold-plural')}
          </Typography>
          {(config.thresholds ?? []).map((threshold, index) => (
            // eslint-disable-next-line react/no-array-index-key -- index-addressed form array, no stable id
            <Card className="m-b-sm" key={index} size="sm">
              <Card.Header
                extra={
                  <ButtonUtility
                    color="tertiary-destructive"
                    data-testid={`remove-threshold-${index}`}
                    icon={Trash01}
                    size="lg"
                    tooltip={t('label.remove')}
                    onClick={() => onRemoveThreshold(index)}
                  />
                }
                title={`${t('label.threshold')} ${index + 1}`}
              />
              <Card.Content>
                <Grid colGap="4" rowGap="2">
                  <Grid.Item span={12}>
                    <div className="tw:flex tw:flex-col tw:gap-1">
                      <Typography size="text-sm">
                        {t('label.row-count-threshold')}
                      </Typography>
                      <Input
                        aria-label={t('label.row-count-threshold')}
                        className="w-full"
                        data-testid={`row-count-threshold-${index}`}
                        type="number"
                        value={threshold.rowCountThreshold.toString()}
                        onChange={(value) =>
                          onThresholdChange(
                            index,
                            'rowCountThreshold',
                            Number(value) || 1
                          )
                        }
                      />
                    </div>
                  </Grid.Item>
                  <Grid.Item span={12}>
                    <div className="tw:flex tw:flex-col tw:gap-1">
                      <Typography size="text-sm">
                        {t('label.profile-sample')}
                      </Typography>
                      <Input
                        aria-label={t('label.profile-sample')}
                        className="w-full"
                        data-testid={`profile-sample-${index}`}
                        type="number"
                        value={threshold.profileSample.toString()}
                        onBlur={() => {
                          if (threshold.profileSample < MIN_PROFILE_SAMPLE) {
                            onThresholdChange(
                              index,
                              'profileSample',
                              MIN_PROFILE_SAMPLE
                            );
                          }
                        }}
                        onChange={(value) =>
                          onThresholdChange(
                            index,
                            'profileSample',
                            Number(value) || 0
                          )
                        }
                      />
                    </div>
                  </Grid.Item>
                  <Grid.Item span={12}>
                    <div className="tw:flex tw:flex-col tw:gap-1">
                      <Typography size="text-sm">
                        {t('label.profile-sample-type')}
                      </Typography>
                      <Select
                        aria-label={t('label.profile-sample-type')}
                        className="w-full"
                        data-testid={`profile-sample-type-${index}`}
                        fontSize="sm"
                        items={profileSampleTypeOptions}
                        value={threshold.profileSampleType ?? null}
                        onChange={(value) =>
                          onThresholdChange(
                            index,
                            'profileSampleType',
                            value as ProfileSampleType
                          )
                        }>
                        {(item) => (
                          <Select.Item
                            id={item.id}
                            key={item.id}
                            label={item.label}
                          />
                        )}
                      </Select>
                    </div>
                  </Grid.Item>
                  <Grid.Item span={12}>
                    <div className="tw:flex tw:flex-col tw:gap-1">
                      <Typography size="text-sm">
                        {t('label.sampling-method-type')}
                      </Typography>
                      <Select
                        aria-label={t('label.sampling-method-type')}
                        className="w-full"
                        data-testid={`sampling-method-type-${index}`}
                        fontSize="sm"
                        items={SAMPLING_METHOD_TYPE_OPTIONS}
                        value={threshold.samplingMethodType ?? null}
                        onChange={(value) =>
                          onThresholdChange(
                            index,
                            'samplingMethodType',
                            value as SamplingMethodType
                          )
                        }>
                        {(item) => (
                          <Select.Item
                            id={item.id}
                            key={item.id}
                            label={item.label}
                          />
                        )}
                      </Select>
                    </div>
                  </Grid.Item>
                </Grid>
              </Card.Content>
            </Card>
          ))}
          <Button
            color="secondary"
            data-testid="add-threshold-btn"
            iconLeading={Plus}
            size="sm"
            onClick={onAddThreshold}>
            {t('label.add-entity', { entity: t('label.threshold') })}
          </Button>
        </>
      )}
    </div>
  );
};

const ProfileSampleConfigField = (props: FieldProps<ProfileSampleConfig>) => {
  const { formData, fieldPathId, onChange: onFieldChange } = props;
  const onChange = useCallback(
    (value?: ProfileSampleConfig) => onFieldChange(value, fieldPathId.path),
    [onFieldChange, fieldPathId.path]
  );
  const { t } = useTranslation();

  const SAMPLE_CONFIG_TYPE_OPTIONS = useMemo(
    () => [
      { id: SampleConfigType.Static, label: t('label.static') },
      { id: SampleConfigType.Dynamic, label: t('label.dynamic') },
    ],
    [t]
  );

  const PROFILE_SAMPLE_TYPE_OPTIONS = useMemo(
    () => [
      { id: ProfileSampleType.Percentage, label: t('label.percentage') },
      { id: ProfileSampleType.Rows, label: t('label.row-plural') },
    ],
    [t]
  );

  const sampleConfigType =
    formData?.sampleConfigType ?? SampleConfigType.Dynamic;
  const config: ICSamplingConfig = pickConfigForType(
    formData?.config,
    sampleConfigType
  );

  const handleConfigTypeChange = useCallback(
    (type: string | number | null) => {
      const newConfig: ICSamplingConfig =
        type === SampleConfigType.Dynamic
          ? { smartSampling: true, thresholds: [] }
          : {};
      onChange({
        sampleConfigType: type as SampleConfigType,
        config: newConfig,
      });
    },
    [onChange]
  );

  const handleStaticFieldChange = useCallback(
    (
      field: keyof ICSamplingConfig,
      value: ICSamplingConfig[keyof ICSamplingConfig]
    ) => {
      onChange({ sampleConfigType, config: { ...config, [field]: value } });
    },
    [sampleConfigType, config, onChange]
  );

  const handleThresholdChange = useCallback(
    (
      index: number,
      field: keyof Threshold,
      value: Threshold[keyof Threshold]
    ) => {
      const thresholds = [...(config.thresholds ?? [])];
      thresholds[index] = { ...thresholds[index], [field]: value };
      onChange({ sampleConfigType, config: { ...config, thresholds } });
    },
    [sampleConfigType, config, onChange]
  );

  const handleAddThreshold = useCallback(() => {
    const thresholds = [...(config.thresholds ?? []), { ...DEFAULT_THRESHOLD }];
    onChange({ sampleConfigType, config: { ...config, thresholds } });
  }, [sampleConfigType, config, onChange]);

  const handleRemoveThreshold = useCallback(
    (index: number) => {
      const thresholds = (config.thresholds ?? []).filter(
        (_, i) => i !== index
      );
      onChange({ sampleConfigType, config: { ...config, thresholds } });
    },
    [sampleConfigType, config, onChange]
  );

  return (
    <div className="profile-sample-config-field">
      <div className="tw:flex tw:flex-col tw:gap-2">
        <Typography size="text-sm">{t('label.sample-config-type')}</Typography>
        <Select
          aria-label={t('label.sample-config-type')}
          className="w-full"
          data-testid="sample-config-type-select"
          fontSize="sm"
          items={SAMPLE_CONFIG_TYPE_OPTIONS}
          value={sampleConfigType}
          onChange={handleConfigTypeChange}>
          {(item) => (
            <Select.Item id={item.id} key={item.id} label={item.label} />
          )}
        </Select>
      </div>

      {sampleConfigType === SampleConfigType.Static && (
        <StaticSampleConfig
          config={config}
          profileSampleTypeOptions={PROFILE_SAMPLE_TYPE_OPTIONS}
          onFieldChange={handleStaticFieldChange}
        />
      )}

      {sampleConfigType === SampleConfigType.Dynamic && (
        <DynamicSampleConfig
          config={config}
          profileSampleTypeOptions={PROFILE_SAMPLE_TYPE_OPTIONS}
          sampleConfigType={sampleConfigType}
          onAddThreshold={handleAddThreshold}
          onChange={onChange}
          onRemoveThreshold={handleRemoveThreshold}
          onThresholdChange={handleThresholdChange}
        />
      )}
    </div>
  );
};

export default ProfileSampleConfigField;
