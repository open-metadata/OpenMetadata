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
  Box,
  Card,
  FieldProp,
  FieldTypes,
  FormField,
  FormItemLabel,
  FormSelectItem,
  getField,
  HelperTextType,
  HookForm,
  Input,
  TimePicker,
  TimePickerValue,
  Typography,
} from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { isEmpty, isNil } from 'lodash';
import { ReactNode, useEffect, useMemo, useRef } from 'react';
import { useForm, type UseFormReturn } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import {
  MAX_LATENCY_UNITS,
  REFRESH_FREQUENCY_UNITS,
  RETENTION_UNITS,
} from '../../../constants/DataContract.constants';
import {
  ContractSLA,
  DataContract,
  Timezone,
} from '../../../generated/entity/data/dataContract';
import { Table } from '../../../generated/entity/data/table';
import { generateSelectOptionsFromString } from '../../../utils/DataContract/DataContractUtils';
import { getColumnOptionsFromTableColumn } from '../../../utils/TablePureUtils';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { ContractFormStep } from '../ContractFormStep/ContractFormStep';

// Number inputs hold strings: the core Input trims its value on blur.
interface ContractSLAFormValues {
  refresh_frequency_interval: string;
  refresh_frequency_unit: FormSelectItem | null;
  max_latency_value: string;
  max_latency_unit: FormSelectItem | null;
  retention_period: string;
  retention_unit: FormSelectItem | null;
  availabilityTime: TimePickerValue | null;
  timezone: FormSelectItem | null;
  columnName: FormSelectItem | null;
}

const toItems = (options: Array<{ label: string; value: string }>) =>
  options.map<FormSelectItem>(({ label, value }) => ({ id: value, label }));

const findItem = (items: FormSelectItem[], id?: string) =>
  items.find((item) => item.id === id) ?? null;

// The backend resolves a bare `columnName` against top-level columns only,
// case-insensitively (`ODCSTableTarget.resolveColumn`), so a leaf name may only
// resolve to a top-level column FQN; a struct child sharing the name would
// retarget the SLA. Anything unmatched returns null and is preserved on save.
const findColumnItem = (
  items: FormSelectItem[],
  topLevelIds: Set<string>,
  id?: string
) => {
  if (!id) {
    return null;
  }
  const name = id.toLowerCase();

  return (
    items.find((item) => item.id === id) ??
    items.find(
      (item) => topLevelIds.has(item.id) && item.label?.toLowerCase() === name
    ) ??
    null
  );
};

// A stored legacy refreshFrequency may carry `interval: null` (the backend
// tolerates missing *or* null intervals for non-minute units); treat both
// null and undefined as "no interval" so either legacy shape seeds blank.
const toNumberString = (value?: number | null) =>
  isNil(value) ? '' : String(value);

const MIN_REFRESH_INTERVAL = 1;
const MAX_REFRESH_INTERVAL = 2_147_483_647;
const WHOLE_NUMBER = /^[0-9]+$/;

const isRefreshInterval = (interval: string) => {
  if (!WHOLE_NUMBER.test(interval)) {
    return false;
  }
  const value = Number(interval);

  return value >= MIN_REFRESH_INTERVAL && value <= MAX_REFRESH_INTERVAL;
};

// The backend deliberately keeps legacy `refreshFrequency` values that carry a
// `unit` but no `interval` readable and round-trippable through unrelated JSON
// patches (see `RefreshFrequencyDeserializer`). The form cannot represent an
// interval-less frequency, so it seeds a blank interval with the stored unit.
// A draft that matches that stored legacy shape is the stored, server-valid
// value, not a user-authored incomplete edit — so it must stay savable even
// after the refresh group is touched (otherwise re-selecting the stored unit
// after a stray change bricks the whole SLA form for the rest of the session).
const matchesStoredLegacyRefreshFrequency = (
  values: Partial<ContractSLAFormValues>,
  storedSLA?: ContractSLA
) => {
  const interval = values.refresh_frequency_interval?.trim();
  const unit = values.refresh_frequency_unit?.id;
  const stored = storedSLA?.refreshFrequency;

  return (
    !interval &&
    Boolean(unit) &&
    isNil(stored?.interval) &&
    stored?.unit === unit
  );
};

const getRefreshFrequencyError = (
  values: Partial<ContractSLAFormValues>,
  t: TFunction,
  storedSLA?: ContractSLA
) => {
  const interval = values.refresh_frequency_interval?.trim();
  const unit = values.refresh_frequency_unit?.id;

  if (!interval && !unit) {
    return undefined;
  }
  // A draft identical to a stored legacy unit-only refreshFrequency is
  // server-valid; preserve it instead of flagging it invalid by shape.
  if (matchesStoredLegacyRefreshFrequency(values, storedSLA)) {
    return undefined;
  }
  if (!interval) {
    return t('message.field-text-is-required', {
      fieldText: t('label.interval'),
    });
  }
  if (!isRefreshInterval(interval)) {
    return t('message.integer-value-out-of-range', {
      min: MIN_REFRESH_INTERVAL,
      max: MAX_REFRESH_INTERVAL,
    });
  }
  if (!unit) {
    return t('message.field-text-is-required', {
      fieldText: t('label.unit'),
    });
  }

  return undefined;
};

const synchronizeRefreshFields = (
  form: UseFormReturn<ContractSLAFormValues>,
  field?: string
) => {
  if (field === 'refresh_frequency_interval' && form.getValues(field) === '') {
    form.setValue('refresh_frequency_unit', null);
    void form.trigger('refresh_frequency_interval');
  }
  if (field === 'refresh_frequency_unit') {
    void form.trigger('refresh_frequency_interval');
  }
};

const toRefreshInterval = (value?: string) => {
  const trimmed = value?.trim();

  return trimmed && isRefreshInterval(trimmed) ? Number(trimmed) : undefined;
};

const toNonNegative = (value?: string) =>
  value === undefined || value === '' || Number(value) < 0
    ? undefined
    : Number(value);

// Parse an `HH:mm` prefix tolerantly so documented, server-supported values
// such as "09:00 UTC" round-trip through the form instead of being dropped.
const toTimeValue = (time?: string): TimePickerValue | null => {
  const match = /^(\d{1,2}):(\d{2})/.exec((time ?? '').trim());

  if (!match) {
    return null;
  }

  const hour = Number(match[1]);
  const minute = Number(match[2]);

  return Number.isInteger(hour) && Number.isInteger(minute)
    ? { hour, minute }
    : null;
};

const toTimeString = ({ hour, minute }: TimePickerValue) =>
  `${String(hour).padStart(2, '0')}:${String(minute).padStart(2, '0')}`;

type ModelledSLAKey =
  | 'availabilityTime'
  | 'timezone'
  | 'columnName'
  | 'maxLatency'
  | 'refreshFrequency'
  | 'retention';

// Maps each RHF field name to the SLA key it feeds, so a single "touched" set
// can track whether the user interacted with any form field behind that key.
const SLA_FIELD_GROUP: Partial<
  Record<keyof ContractSLAFormValues, ModelledSLAKey>
> = {
  availabilityTime: 'availabilityTime',
  timezone: 'timezone',
  columnName: 'columnName',
  max_latency_value: 'maxLatency',
  max_latency_unit: 'maxLatency',
  refresh_frequency_interval: 'refreshFrequency',
  refresh_frequency_unit: 'refreshFrequency',
  retention_period: 'retention',
  retention_unit: 'retention',
};

const toModelledSLA = (
  values: Partial<ContractSLAFormValues>
): Pick<ContractSLA, ModelledSLAKey> => {
  const refreshInterval = toRefreshInterval(values.refresh_frequency_interval);
  const maxLatency = toNonNegative(values.max_latency_value);
  const retention = toNonNegative(values.retention_period);

  return {
    availabilityTime: values.availabilityTime
      ? toTimeString(values.availabilityTime)
      : undefined,
    timezone: values.timezone?.id as Timezone | undefined,
    columnName: values.columnName?.id,
    maxLatency:
      values.max_latency_unit && maxLatency !== undefined
        ? {
            unit: values.max_latency_unit.id as NonNullable<
              ContractSLA['maxLatency']
            >['unit'],
            value: maxLatency,
          }
        : undefined,
    refreshFrequency:
      values.refresh_frequency_unit && refreshInterval !== undefined
        ? {
            interval: refreshInterval,
            unit: values.refresh_frequency_unit.id as NonNullable<
              ContractSLA['refreshFrequency']
            >['unit'],
          }
        : undefined,
    retention:
      values.retention_unit && retention !== undefined
        ? {
            period: retention,
            unit: values.retention_unit.id as NonNullable<
              ContractSLA['retention']
            >['unit'],
          }
        : undefined,
  };
};

// Start from the stored SLA so values the form cannot round-trip (a
// "09:00 UTC" availabilityTime, an unmatched columnName, unmodeled keys —
// ContractSLA is an open type) survive a save instead of becoming JSON-Patch
// `remove` ops. A modeled key is removed only once the user touched and
// cleared it, so clearing a field the form could not seed still removes it.
const toContractSLA = (
  values: Partial<ContractSLAFormValues>,
  storedSLA: ContractSLA,
  touched: Set<ModelledSLAKey>
): ContractSLA => {
  const sla: ContractSLA = { ...storedSLA };

  Object.entries(toModelledSLA(values)).forEach(([key, value]) => {
    const modelledKey = key as ModelledSLAKey;
    if (value !== undefined) {
      sla[key] = value;
    } else if (touched.has(modelledKey)) {
      // A draft matching a stored legacy unit-only refreshFrequency is the
      // stored value itself; keep it (already present via the shallow copy)
      // instead of emitting a destructive JSON-Patch `remove` op.
      if (
        modelledKey === 'refreshFrequency' &&
        matchesStoredLegacyRefreshFrequency(values, storedSLA)
      ) {
        return;
      }
      delete sla[key];
    }
  });

  return sla;
};

export const ContractSLAFormTab: React.FC<{
  onChange: (data: Partial<DataContract>) => void;
  onRefreshValidityChange?: (isValid: boolean) => void;
  onPrev: () => void;
  initialValues?: Partial<DataContract>;
  buttonProps: {
    nextLabel?: string;
    prevLabel?: string;
    isNextVisible?: boolean;
  };
}> = ({
  onChange,
  onRefreshValidityChange,
  onPrev,
  buttonProps,
  initialValues,
}) => {
  const { t } = useTranslation();
  const { data: tableData } = useGenericContext();

  const { columnItems, topLevelColumnIds } = useMemo(() => {
    const { columns } = tableData as Table;
    const topLevelColumnIds = new Set(
      (columns ?? []).map((column) => column.fullyQualifiedName ?? column.name)
    );

    return {
      // Freshness evaluation resolves only top-level columns.
      columnItems: isEmpty(columns)
        ? []
        : toItems(
            getColumnOptionsFromTableColumn(columns, true).filter((opt) =>
              topLevelColumnIds.has(opt.value)
            )
          ),
      topLevelColumnIds,
    };
  }, [tableData]);

  const { refreshUnitItems, latencyUnitItems, retentionUnitItems } = useMemo(
    () => ({
      refreshUnitItems: toItems(
        generateSelectOptionsFromString(REFRESH_FREQUENCY_UNITS)
      ),
      latencyUnitItems: toItems(
        generateSelectOptionsFromString(MAX_LATENCY_UNITS)
      ),
      retentionUnitItems: toItems(
        generateSelectOptionsFromString(RETENTION_UNITS)
      ),
    }),
    []
  );

  const timezoneItems = useMemo<FormSelectItem[]>(
    () => Object.values(Timezone).map((tz) => ({ id: tz, label: tz })),
    []
  );

  const toFormValues = (
    contract?: Partial<DataContract>
  ): ContractSLAFormValues => {
    const sla = contract?.sla;

    return {
      refresh_frequency_interval: toNumberString(
        sla?.refreshFrequency?.interval
      ),
      refresh_frequency_unit: findItem(
        refreshUnitItems,
        sla?.refreshFrequency?.unit
      ),
      max_latency_value: toNumberString(sla?.maxLatency?.value),
      max_latency_unit: findItem(latencyUnitItems, sla?.maxLatency?.unit),
      retention_period: toNumberString(sla?.retention?.period),
      retention_unit: findItem(retentionUnitItems, sla?.retention?.unit),
      availabilityTime: toTimeValue(sla?.availabilityTime),
      timezone: findItem(timezoneItems, sla?.timezone),
      columnName: findColumnItem(
        columnItems,
        topLevelColumnIds,
        sla?.columnName
      ),
    };
  };

  const form = useForm<ContractSLAFormValues>({
    defaultValues: toFormValues(initialValues),
    mode: 'onChange',
  });

  useEffect(() => {
    if (initialValues) {
      form.reset(toFormValues(initialValues));
    }
  }, [initialValues]);

  // Keep the latest stored SLA available to the `watch` subscription without
  // forcing a re-subscribe whenever the parent re-renders the contract.
  const storedSLARef = useRef<ContractSLA | undefined>(initialValues?.sla);
  useEffect(() => {
    storedSLARef.current = initialValues?.sla;
  });

  // Track which SLA field groups the user has touched, so a cleared value is
  // removed even when the form could not seed the stored value (e.g. an
  // unparseable availabilityTime or an unmatched columnName). Reset whenever
  // a new contract is loaded.
  const touchedSLAFieldsRef = useRef<Set<ModelledSLAKey>>(new Set());
  useEffect(() => {
    if (initialValues) {
      touchedSLAFieldsRef.current = new Set();
    }
  }, [initialValues]);

  useEffect(() => {
    const { unsubscribe } = form.watch((_, { type, name }) => {
      if (type !== 'change') {
        return;
      }

      const group = name
        ? SLA_FIELD_GROUP[name as keyof ContractSLAFormValues]
        : undefined;
      const touched = touchedSLAFieldsRef.current;
      if (group) {
        touched.add(group);
      }

      synchronizeRefreshFields(form, name);
      const draft = form.getValues();
      const error = touched.has('refreshFrequency')
        ? getRefreshFrequencyError(draft, t, storedSLARef.current)
        : undefined;
      onRefreshValidityChange?.(!error);

      if (error) {
        return;
      }

      onChange({
        sla: toContractSLA(draft, storedSLARef.current ?? {}, touched),
      });
    });

    return unsubscribe;
  }, [form, onChange, onRefreshValidityChange, t]);

  const numberField = (
    name: keyof ContractSLAFormValues,
    label: string,
    testId: string
  ): FieldProp => ({
    id: name,
    label,
    name,
    placeholder: t('label.enter-entity', { entity: label }),
    props: { 'data-testid': testId, size: 'md' },
    required: true,
    rules: {
      required: t('message.field-text-is-required', { fieldText: label }),
      min: {
        value: 0,
        message: t('message.entity-size-less-than', { entity: label, min: 0 }),
      },
    },
    type: FieldTypes.NUMBER,
  });

  const unitField = (
    name: keyof ContractSLAFormValues,
    options: FormSelectItem[],
    testId: string,
    required = true
  ): FieldProp => ({
    id: name,
    label: t('label.unit'),
    name,
    placeholder: t('label.select-entity', { entity: t('label.unit') }),
    props: { 'data-testid': testId, options, size: 'md' },
    required,
    type: FieldTypes.SELECT,
  });

  const renderCard = (
    title: string,
    description: string,
    children: ReactNode
  ) => (
    <Card className="sla-form-card-container">
      <Card.Content>
        <Typography
          className="sla-form-card-title tw:block"
          color="secondary"
          size="text-sm"
          weight="semibold">
          {title}
        </Typography>
        <Typography
          className="sla-form-card-description tw:mb-6 tw:block"
          color="secondary"
          size="text-sm">
          {description}
        </Typography>
        {children}
      </Card.Content>
    </Card>
  );

  const renderPair = (left: ReactNode, right: ReactNode) => (
    <div className="tw:grid tw:grid-cols-2 tw:gap-6">
      <div>{left}</div>
      <div>{right}</div>
    </div>
  );

  return (
    <ContractFormStep
      className="sla-container"
      description={t('message.data-contract-sla-description')}
      prevLabel={buttonProps.prevLabel}
      title={t('label.sla')}
      onPrev={onPrev}>
      <HookForm className="tw:flex tw:flex-col tw:gap-3" form={form}>
        {renderCard(
          t('label.refresh-frequency'),
          t('message.refresh-frequency-contract-description'),
          renderPair(
            <FormField
              control={form.control}
              name="refresh_frequency_interval"
              rules={{
                validate: () =>
                  getRefreshFrequencyError(
                    form.getValues(),
                    t,
                    storedSLARef.current
                  ),
              }}>
              {({ field, fieldState }) => (
                // A number input reports incomplete edits like "15e" as empty.
                <Box className="tw:gap-1.5" direction="col">
                  <FormItemLabel label={t('label.interval')} />
                  <Input
                    aria-label={t('label.interval')}
                    data-testid="refresh-frequency-interval-input"
                    hint={fieldState.error?.message}
                    inputMode="numeric"
                    isInvalid={fieldState.invalid}
                    name={field.name}
                    placeholder={t('label.enter-entity', {
                      entity: t('label.interval'),
                    })}
                    ref={field.ref}
                    size="md"
                    value={field.value}
                    onBlur={field.onBlur}
                    onChange={field.onChange}
                  />
                </Box>
              )}
            </FormField>,
            getField(
              unitField(
                'refresh_frequency_unit',
                refreshUnitItems,
                'refresh-frequency-unit-select',
                false
              )
            )
          )
        )}
        {renderCard(
          t('label.max-latency'),
          t('message.max-latency-contract-description'),
          renderPair(
            getField(
              numberField(
                'max_latency_value',
                t('label.value'),
                'max-latency-value-input'
              )
            ),
            getField(
              unitField(
                'max_latency_unit',
                latencyUnitItems,
                'max-latency-unit-select'
              )
            )
          )
        )}
        {renderCard(
          t('label.availability-time'),
          t('message.availability-time-contract-description'),
          renderPair(
            <FormField control={form.control} name="availabilityTime">
              {({ field }) => (
                <Box className="tw:gap-1.5" direction="col">
                  <FormItemLabel label={t('label.time')} />
                  <TimePicker
                    aria-label={t('label.time')}
                    data-testid="availability"
                    hourCycle={24}
                    size="md"
                    value={field.value}
                    onChange={field.onChange}
                  />
                </Box>
              )}
            </FormField>,
            getField({
              helperText: t(
                'message.contract-sla-timezone-availability-default'
              ),
              helperTextType: HelperTextType.TOOLTIP,
              id: 'timezone',
              label: t('label.timezone'),
              name: 'timezone',
              placeholder: t('label.select-entity', {
                entity: t('label.timezone'),
              }),
              props: {
                'data-testid': 'timezone-select',
                options: timezoneItems,
              },
              type: FieldTypes.AUTOCOMPLETE,
            })
          )
        )}
        {renderCard(
          t('label.retention'),
          t('message.time-line-data-retention-description'),
          renderPair(
            getField(
              numberField(
                'retention_period',
                t('label.period'),
                'retention-period-input'
              )
            ),
            getField(
              unitField(
                'retention_unit',
                retentionUnitItems,
                'retention-unit-select'
              )
            )
          )
        )}
        {renderCard(
          t('label.column'),
          t('message.contract-sla-column-name-description'),
          getField({
            id: 'columnName-select',
            label: t('label.column-name'),
            name: 'columnName',
            placeholder: t('label.please-enter-entity-name', {
              entity: t('label.column'),
            }),
            props: {
              'data-testid': 'columnName-select',
              options: columnItems,
            },
            type: FieldTypes.AUTOCOMPLETE,
          })
        )}
      </HookForm>
    </ContractFormStep>
  );
};
