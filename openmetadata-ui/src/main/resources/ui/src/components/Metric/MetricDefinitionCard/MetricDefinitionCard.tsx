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
  Alert,
  Box,
  Button,
  Card,
  Dialog,
  Input,
  Modal,
  ModalOverlay,
  Select,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Calendar,
  Edit01,
  Percent01,
  Tag01,
  Variable01 as Variable,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import type { TFunction } from 'i18next';
import type { ReactNode } from 'react';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type {
  ChangeDescription,
  Metric,
} from '../../../generated/entity/data/metric';
import {
  Language,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityVersionByField } from '../../../utils/EntityVersionUtilsPure';
import {
  getMetricEnumLabel,
  getMetricLanguageLabel,
} from '../../../utils/MetricEntityUtils/MetricDisplayUtils';
import {
  getSelectedUnit,
  getUnitOptions,
  getUnitPayload,
} from '../../../utils/MetricEntityUtils/MetricSettingsUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { stringToHTML } from '../../../utils/RichTextStringUtils';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import MetricExpression from '../MetricExpression/MetricExpression';

interface MetricDefinitionCardProps {
  metric?: Metric;
  onUpdate?: (updatedData: Metric, key?: keyof Metric) => Promise<void>;
  canEdit?: boolean;
  changeDescription?: ChangeDescription;
}

interface DefinitionFieldProps {
  children: ReactNode;
  label: string;
  testId: string;
}

const EMPTY_DEFINITION_VALUE = '__none__';

const DefinitionField = ({ children, label, testId }: DefinitionFieldProps) => (
  <Box className="tw:min-w-0" data-testid={testId} direction="col" gap={1}>
    <Typography
      className="tw:uppercase tw:tracking-wide tw:text-tertiary"
      size="text-xs"
      weight="semibold">
      {label}
    </Typography>
    <Box align="center" className="tw:min-h-6 tw:text-primary" gap={2}>
      {children}
    </Box>
  </Box>
);

const getOptionalMetricEnumLabel = (t: TFunction, value?: string): string =>
  value ? getMetricEnumLabel(t, value) : t('label.empty-dash');

const getMetricUnitLabel = (t: TFunction, metric: Metric): string => {
  if (metric.customUnitOfMeasurement) {
    return metric.customUnitOfMeasurement;
  }

  return getOptionalMetricEnumLabel(t, metric.unitOfMeasurement);
};

const getVersionedUnitValue = (
  metric: Metric,
  changeDescription: ChangeDescription
): string => {
  const unit = getEntityVersionByField(
    changeDescription,
    'unitOfMeasurement',
    metric.unitOfMeasurement ?? ''
  );
  const customUnit = getEntityVersionByField(
    changeDescription,
    'customUnitOfMeasurement',
    metric.customUnitOfMeasurement ?? ''
  );

  return metric.unitOfMeasurement === UnitOfMeasurement.Other && customUnit
    ? customUnit
    : unit;
};

const getDefinitionEnumValue = (
  t: TFunction,
  field: 'metricType' | 'granularity',
  value?: string,
  changeDescription?: ChangeDescription
): ReactNode =>
  changeDescription
    ? stringToHTML(
        getEntityVersionByField(changeDescription, field, value ?? '')
      )
    : getOptionalMetricEnumLabel(t, value);

const getDefinitionUnitDisplay = (
  t: TFunction,
  metric: Metric,
  changeDescription?: ChangeDescription
): ReactNode =>
  changeDescription
    ? stringToHTML(getVersionedUnitValue(metric, changeDescription))
    : getMetricUnitLabel(t, metric);

interface MetricDefinitionEditDialogProps {
  metric: Metric;
  open: boolean;
  onClose: () => void;
  onUpdate: (updatedData: Metric, key?: keyof Metric) => Promise<void>;
}

const MetricDefinitionEditDialog = ({
  metric,
  onClose,
  onUpdate,
  open,
}: MetricDefinitionEditDialogProps) => {
  const { t } = useTranslation();
  const [metricType, setMetricType] = useState(metric.metricType);
  const [granularity, setGranularity] = useState(metric.granularity);
  const customUnits = useApplicationStore(
    (state) => state.appPreferences.metricSettings?.customUnits
  );
  const unitOptions = getUnitOptions(t, customUnits);
  const selectedUnit = getSelectedUnit(metric, unitOptions);
  const [unit, setUnit] = useState(selectedUnit);
  const [customUnit, setCustomUnit] = useState(
    metric.customUnitOfMeasurement ?? ''
  );
  const [language, setLanguage] = useState(
    metric.metricExpression?.language ?? Language.SQL
  );
  const [code, setCode] = useState(metric.metricExpression?.code ?? '');
  const [customUnitError, setCustomUnitError] = useState<string>();
  const [isSaving, setIsSaving] = useState(false);
  const [saveError, setSaveError] = useState(false);

  useEffect(() => {
    if (!open) {
      return;
    }
    setMetricType(metric.metricType);
    setGranularity(metric.granularity);
    setUnit(selectedUnit);
    setCustomUnit(metric.customUnitOfMeasurement ?? '');
    setLanguage(metric.metricExpression?.language ?? Language.SQL);
    setCode(metric.metricExpression?.code ?? '');
    setCustomUnitError(undefined);
    setSaveError(false);
  }, [metric, open, selectedUnit]);

  const handleSave = async () => {
    const requiredCustomUnitError =
      unit === UnitOfMeasurement.Other && !customUnit.trim()
        ? t('label.field-required', {
            field: t('label.unit-of-measurement'),
          })
        : undefined;
    setCustomUnitError(requiredCustomUnitError);
    if (requiredCustomUnitError) {
      return;
    }

    setIsSaving(true);
    setSaveError(false);
    try {
      await onUpdate({
        ...metric,
        metricType,
        granularity,
        ...getUnitPayload(unit, customUnit),
        // The expression is optional (API, import and ingestion can omit it), so an empty code
        // must not block editing the type, granularity or unit. An existing expression keeps its
        // language (ingestion stores `External` with no formula); only the code is cleared.
        metricExpression:
          code.trim() || metric.metricExpression
            ? {
                ...metric.metricExpression,
                code: code.trim() || undefined,
                language,
              }
            : undefined,
      });
      onClose();
    } catch {
      setSaveError(true);
    } finally {
      setIsSaving(false);
    }
  };

  return (
    <ModalOverlay
      isDismissable={!isSaving}
      isOpen={open}
      onOpenChange={(isOpen) => !isOpen && !isSaving && onClose()}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="metric-definition-edit-dialog"
          title={t('label.edit-entity', { entity: t('label.definition') })}
          width={720}
          onClose={onClose}>
          <Dialog.Content className="tw:max-h-[70vh] tw:overflow-y-auto">
            <Box direction="col" gap={4}>
              {saveError && (
                <Alert
                  title={t('server.entity-updating-error', {
                    entityName: getEntityName(metric),
                  })}
                  variant="error"
                />
              )}
              <Box className="tw:grid tw:grid-cols-1 tw:gap-4 tw:sm:grid-cols-2">
                <Select
                  data-testid="metric-definition-type-select"
                  isDisabled={isSaving}
                  label={t('label.metric-type')}
                  selectedKey={metricType ?? EMPTY_DEFINITION_VALUE}
                  onSelectionChange={(key) =>
                    key !== null &&
                    setMetricType(
                      key === EMPTY_DEFINITION_VALUE
                        ? undefined
                        : (key as MetricType)
                    )
                  }>
                  <Select.Item
                    id={EMPTY_DEFINITION_VALUE}
                    label={t('label.none')}
                  />
                  {Object.values(MetricType).map((value) => (
                    <Select.Item
                      id={value}
                      key={value}
                      label={getMetricEnumLabel(t, value)}
                    />
                  ))}
                </Select>
                <Select
                  data-testid="metric-definition-granularity-select"
                  isDisabled={isSaving}
                  label={t('label.granularity')}
                  selectedKey={granularity ?? EMPTY_DEFINITION_VALUE}
                  onSelectionChange={(key) =>
                    key !== null &&
                    setGranularity(
                      key === EMPTY_DEFINITION_VALUE
                        ? undefined
                        : (key as MetricGranularity)
                    )
                  }>
                  <Select.Item
                    id={EMPTY_DEFINITION_VALUE}
                    label={t('label.none')}
                  />
                  {Object.values(MetricGranularity).map((value) => (
                    <Select.Item
                      id={value}
                      key={value}
                      label={getMetricEnumLabel(t, value)}
                    />
                  ))}
                </Select>
                <Select
                  data-testid="metric-definition-unit-select"
                  isDisabled={isSaving}
                  label={t('label.unit-of-measurement')}
                  selectedKey={unit ?? EMPTY_DEFINITION_VALUE}
                  onSelectionChange={(key) => {
                    if (key === null) {
                      return;
                    }
                    setUnit(
                      key === EMPTY_DEFINITION_VALUE ? undefined : String(key)
                    );
                    setCustomUnitError(undefined);
                  }}>
                  <Select.Item
                    id={EMPTY_DEFINITION_VALUE}
                    label={t('label.none')}
                  />
                  {unitOptions.map(({ value, label }) => (
                    <Select.Item id={value} key={value} label={label} />
                  ))}
                </Select>
                {unit === UnitOfMeasurement.Other && (
                  <Input
                    isRequired
                    hint={customUnitError}
                    inputDataTestId="metric-definition-custom-unit"
                    isDisabled={isSaving}
                    isInvalid={Boolean(customUnitError)}
                    label={t('label.enter-custom-unit-of-measurement')}
                    value={customUnit}
                    onChange={(value) => {
                      setCustomUnit(value);
                      setCustomUnitError(undefined);
                    }}
                  />
                )}
              </Box>
              <Select
                data-testid="metric-definition-language-select"
                isDisabled={isSaving}
                label={t('label.language')}
                selectedKey={language}
                onSelectionChange={(key) =>
                  key !== null && setLanguage(key as Language)
                }>
                {Object.values(Language).map((value) => (
                  <Select.Item
                    id={value}
                    key={value}
                    label={getMetricLanguageLabel(t, value)}
                  />
                ))}
              </Select>
              <TextArea
                data-testid="metric-definition-code"
                isDisabled={isSaving}
                label={t('label.code')}
                rows={8}
                value={code}
                onChange={setCode}
              />
            </Box>
          </Dialog.Content>
          <Dialog.Footer>
            <Button color="secondary" isDisabled={isSaving} onPress={onClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="metric-definition-save"
              isLoading={isSaving}
              onPress={handleSave}>
              {t('label.save')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

const MetricDefinitionCard = ({
  metric: metricProp,
  onUpdate: onUpdateProp,
  canEdit,
  changeDescription,
}: MetricDefinitionCardProps) => {
  const { t } = useTranslation();
  const [isEditing, setIsEditing] = useState(false);
  const {
    data: contextMetric,
    onUpdate: contextUpdate,
    permissions,
    isVersionView,
  } = useGenericContext<Metric>();
  const metric = metricProp ?? contextMetric;
  const onUpdate = onUpdateProp ?? contextUpdate;
  const { canEditAll } = getDerivedPermissionFlags(permissions);
  const allowEdit =
    canEdit ?? Boolean(canEditAll && !isVersionView && onUpdate);

  const typeValue = getDefinitionEnumValue(
    t,
    'metricType',
    metric.metricType,
    changeDescription
  );
  const unitValue = getDefinitionUnitDisplay(t, metric, changeDescription);
  const granularityValue = getDefinitionEnumValue(
    t,
    'granularity',
    metric.granularity,
    changeDescription
  );

  return (
    <Card className="tw:shadow-xs" data-testid="metric-definition-card">
      <Card.Header
        className="tw:items-center"
        extra={
          allowEdit && !metric.deleted ? (
            <Button
              className="tw:shadow-none tw:after:outline-dashed"
              color="secondary"
              data-testid="metric-definition-edit"
              iconLeading={Edit01}
              size="xs"
              onPress={() => setIsEditing(true)}>
              {t('label.edit')}
            </Button>
          ) : undefined
        }
        title={
          <Box align="center" gap={2}>
            <Variable
              aria-hidden="true"
              className="tw:size-4 tw:shrink-0 tw:text-fg-tertiary"
              data-testid="metric-definition-icon"
            />
            {t('label.definition')}
          </Box>
        }
      />
      <Card.Content>
        <Box direction="col" gap={5}>
          <MetricExpression
            isEmbedded
            changeDescription={changeDescription}
            metric={metric}
          />
          {/* Columns follow the card's width, not the viewport's: the card is often narrow (version
              view, beside a panel), where viewport breakpoints let one-word labels overlap. */}
          <Box
            className="tw:grid tw:grid-cols-[repeat(auto-fit,minmax(--spacing(40),1fr))] tw:gap-4"
            data-testid="metric-definition-fields">
            <DefinitionField
              label={t('label.metric-type')}
              testId="metric-definition-type">
              <Tag01
                aria-hidden="true"
                className="tw:size-4 tw:text-fg-quaternary"
              />
              <Typography
                className="tw:font-mono tw:uppercase tw:tracking-wide"
                size="text-sm"
                weight="semibold">
                {typeValue}
              </Typography>
            </DefinitionField>
            <DefinitionField
              label={t('label.unit-of-measurement')}
              testId="metric-definition-unit">
              <Percent01
                aria-hidden="true"
                className="tw:size-4 tw:text-fg-quaternary"
              />
              <Typography
                className={classNames('tw:font-mono tw:tracking-wide', {
                  'tw:uppercase': !metric.customUnitOfMeasurement,
                })}
                size="text-sm"
                weight="semibold">
                {unitValue}
              </Typography>
            </DefinitionField>
            <DefinitionField
              label={t('label.granularity')}
              testId="metric-definition-granularity">
              <Calendar
                aria-hidden="true"
                className="tw:size-4 tw:text-fg-quaternary"
              />
              <Typography
                className="tw:font-mono tw:uppercase tw:tracking-wide"
                size="text-sm"
                weight="semibold">
                {granularityValue}
              </Typography>
            </DefinitionField>
          </Box>
        </Box>
      </Card.Content>
      {onUpdate && (
        <MetricDefinitionEditDialog
          metric={metric}
          open={isEditing}
          onClose={() => setIsEditing(false)}
          onUpdate={onUpdate}
        />
      )}
    </Card>
  );
};

export default MetricDefinitionCard;
