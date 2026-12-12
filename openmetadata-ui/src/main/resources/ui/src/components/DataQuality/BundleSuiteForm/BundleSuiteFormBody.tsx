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
import {
  Alert,
  Box,
  Card,
  FieldProp,
  FieldTypes,
  FormField,
  FormItemLabel,
  FormItemLayout,
  getField,
} from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { UseFormReturn, useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { MAX_NAME_LENGTH } from '../../../constants/constants';
import { COMPACT_RICH_TEXT_EDITOR_CLASS } from '../../../constants/DataQuality.constants';
import {
  DEFAULT_PIPELINE_TIMEZONE,
  DEFAULT_SCHEDULE_CRON_DAILY,
} from '../../../constants/Schedular.constants';
import { useLimitStore } from '../../../context/LimitsProvider/useLimitsStore';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { getScheduleOptionsFromSchedules } from '../../../utils/CronExpressionUtils';
import { getPopupContainer } from '../../../utils/formPureUtils';
import RichTextEditor from '../../common/RichTextEditor/RichTextEditor';
import ScheduleInterval from '../../Settings/Services/AddIngestion/Steps/ScheduleInterval';
import { AddTestCaseList } from '../AddTestCaseList/AddTestCaseList.component';
import { AddTestCaseListChangePayload } from '../AddTestCaseList/AddTestCaseList.interface';
import {
  BundleSuiteFormData,
  BundleSuiteFormProps,
} from './BundleSuiteForm.interface';

export interface BundleSuiteFormBodyProps {
  form: UseFormReturn<BundleSuiteFormData>;
  initialValues?: BundleSuiteFormProps['initialValues'];
  errorMessage?: string;
  onErrorDismiss?: () => void;
}

const BundleSuiteFormBody: FC<BundleSuiteFormBodyProps> = ({
  form,
  initialValues,
  errorMessage,
  onErrorDismiss,
}: BundleSuiteFormBodyProps) => {
  const { t } = useTranslation();
  const { config } = useLimitStore();
  const { permissions } = usePermissionProvider();
  const { ingestionPipeline } = permissions;

  const initialTestCases = useMemo(
    () => initialValues?.testCases ?? [],
    [initialValues?.testCases]
  );

  const [testCaseSelectionPayload, setTestCaseSelectionPayload] =
    useState<AddTestCaseListChangePayload>(() => ({
      selectAll: false,
      includeIds: initialTestCases.map((tc) => tc.id ?? '').filter(Boolean),
      excludeIds: [],
      testCases: initialTestCases,
    }));

  // The drawer stays mounted, so re-seed the selection when it reopens with a
  // different set of initial test cases. Keyed on the id signature (not the
  // array reference) so a re-render with the same data does not clobber the
  // user's in-progress selection.
  const initialTestCaseSignature = initialTestCases
    .map((tc) => tc.id ?? '')
    .filter(Boolean)
    .join(',');
  useEffect(() => {
    setTestCaseSelectionPayload({
      selectAll: false,
      includeIds: initialTestCases.map((tc) => tc.id ?? '').filter(Boolean),
      excludeIds: [],
      testCases: initialTestCases,
    });
  }, [initialTestCaseSignature]);

  const enableScheduler = useWatch({
    control: form.control,
    name: 'enableScheduler',
  });

  const pipelineSchedules = useMemo(() => {
    return config?.limits?.config.featureLimits.find(
      (feature) => feature.name === 'dataQuality'
    )?.pipelineSchedules;
  }, [config]);

  const schedulerOptions = useMemo(() => {
    if (isEmpty(pipelineSchedules) || !pipelineSchedules) {
      return undefined;
    }

    return getScheduleOptionsFromSchedules(pipelineSchedules);
  }, [pipelineSchedules]);

  const selectedTestNames = useMemo(() => {
    return testCaseSelectionPayload.testCases
      ?.map((tc) => tc.name ?? '')
      .filter(Boolean);
  }, [testCaseSelectionPayload.testCases]);

  const handleTestCaseSelection = useCallback(
    (payload: AddTestCaseListChangePayload) => {
      setTestCaseSelectionPayload(payload);
      form.setValue('testCaseSelection', payload);
    },
    [form]
  );

  const nameField: FieldProp = {
    name: 'name',
    label: t('label.name'),
    type: FieldTypes.TEXT,
    required: true,
    placeholder: t('label.enter-entity', { entity: t('label.name') }),
    props: { 'data-testid': 'test-suite-name' },
    id: 'root/name',
    rules: {
      required: t('label.field-required', { field: t('label.name') }),
      maxLength: {
        value: MAX_NAME_LENGTH,
        message: t('message.entity-maximum-size', {
          entity: t('label.name'),
          max: MAX_NAME_LENGTH,
        }),
      },
    },
  };

  // Label-less: the title/description sit beside the toggle in the
  // card-title-container (matching main's horizontal scheduler header), so the
  // switch itself only needs an aria-label.
  const enableSchedulerField: FieldProp = {
    name: 'enableScheduler',
    label: '',
    type: FieldTypes.SWITCH,
    required: false,
    id: 'root/enableScheduler',
    formItemLayout: FormItemLayout.HORIZONTAL,
    props: {
      'data-testid': 'scheduler-toggle',
      'aria-label': t('label.create-entity', { entity: t('label.pipeline') }),
    },
  };

  const pipelineNameField: FieldProp = {
    name: 'pipelineName',
    label: t('label.name'),
    type: FieldTypes.TEXT,
    required: false,
    placeholder: t('label.enter-entity', { entity: t('label.name') }),
    props: { 'data-testid': 'pipeline-name' },
    id: 'root/pipelineName',
  };

  const enableDebugLogField: FieldProp = {
    name: 'enableDebugLog',
    label: t('label.enable-debug-log'),
    type: FieldTypes.SWITCH,
    required: false,
    id: 'root/enableDebugLog',
    formItemLayout: FormItemLayout.HORIZONTAL,
    props: {
      'data-testid': 'enable-debug-log',
    },
  };

  const raiseOnErrorField: FieldProp = {
    name: 'raiseOnError',
    label: t('label.raise-on-error'),
    type: FieldTypes.SWITCH,
    required: false,
    id: 'root/raiseOnError',
    formItemLayout: FormItemLayout.HORIZONTAL,
    props: {
      'data-testid': 'raise-on-error',
    },
  };

  return (
    <div className="bundle-suite-form bundle-suite-form-body tw:relative">
      {errorMessage && (
        <div className="tw:sticky tw:top-0 tw:z-10">
          <Alert
            closable
            title={t('label.error')}
            variant="error"
            onClose={onErrorDismiss}>
            {errorMessage}
          </Alert>
        </div>
      )}

      <Card className="tw:mb-5" data-testid="basic-info-card">
        <Card.Content>
          <Box direction="col" gap={4}>
            {getField(nameField)}

            <FormField control={form.control} name="description">
              {({ field }) => (
                <div
                  className="tw:flex tw:flex-col tw:gap-1"
                  data-testid="test-suite-description"
                  id="root/description">
                  <FormItemLabel label={t('label.description')} />
                  <RichTextEditor
                    className={COMPACT_RICH_TEXT_EDITOR_CLASS}
                    initialValue={field.value ?? ''}
                    onTextChange={field.onChange}
                  />
                </div>
              )}
            </FormField>
          </Box>
        </Card.Content>
      </Card>

      <FormField
        control={form.control}
        name="testCaseSelection"
        rules={{
          validate: (value) => {
            const valid =
              value && (value.selectAll || (value.includeIds?.length ?? 0) > 0);

            return valid
              ? true
              : t('label.field-required', {
                  field: t('label.test-case-plural'),
                });
          },
        }}>
        {() => (
          <Card
            className="tw:mb-5"
            data-testid="test-case-selection-card"
            variant="muted">
            <Card.Content>
              <Box direction="col" gap={4}>
                <FormItemLabel required label={t('label.test-case-plural')} />
                <AddTestCaseList
                  // The drawer renders inside a react-aria overlay (fixed inset-0)
                  // that intercepts pointer events. Render the filter dropdowns
                  // within the drawer body so their menus stack above the overlay
                  // instead of portaling to document.body underneath it.
                  getPopupContainer={getPopupContainer}
                  selectedTest={selectedTestNames}
                  showButton={false}
                  onChange={handleTestCaseSelection}
                />
              </Box>
            </Card.Content>
          </Card>
        )}
      </FormField>

      {ingestionPipeline.Create && (
        <Card
          className="scheduler-section tw:mb-5"
          data-testid="scheduler-card">
          <Card.Content>
            <Box direction="col" gap={4}>
              <div className="tw:flex tw:items-center tw:gap-3">
                {getField(enableSchedulerField)}
                <div>
                  <p className="tw:m-0 tw:font-semibold tw:text-secondary">
                    {t('label.create-entity', { entity: t('label.pipeline') })}
                  </p>
                  <p className="tw:mt-0 tw:mb-5 tw:text-tertiary">
                    {`${t('message.pipeline-entity-description', {
                      entity: t('label.bundle-suite'),
                    })} (${t('label.optional')})`}
                  </p>
                </div>
              </div>

              {enableScheduler && (
                <>
                  {getField(pipelineNameField)}

                  <FormField control={form.control} name="cron">
                    {({ field }) => (
                      <div>
                        <FormItemLabel label={t('label.schedule-interval')} />
                        <ScheduleInterval
                          defaultSchedule={DEFAULT_SCHEDULE_CRON_DAILY}
                          entity={t('label.test-suite')}
                          includePeriodOptions={schedulerOptions}
                          timezone={DEFAULT_PIPELINE_TIMEZONE}
                          value={field.value || undefined}
                          onChange={(cron) => field.onChange(cron ?? '')}
                        />
                      </div>
                    )}
                  </FormField>

                  {getField(enableDebugLogField)}

                  {getField(raiseOnErrorField)}
                </>
              )}
            </Box>
          </Card.Content>
        </Card>
      )}
    </div>
  );
};

export default BundleSuiteFormBody;
