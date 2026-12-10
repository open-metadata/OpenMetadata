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
import { CalendarDate } from '@internationalized/date';
import { Box, DatePicker, TimePicker } from '@openmetadata/ui-core-components';
import { DateTime } from 'luxon';
import { FormEvent, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useReportDirty } from '../../../../../hooks/common/useReportDirty';
import { formatCustomPropertyDateTime } from '../../../../../utils/CustomProperty.utils';
import {
  CustomPropertyRenderer,
  PropertyEditProps,
  PropertyViewProps,
} from '../CustomPropertyCard.interface';
import { getPropertyTypeMeta } from '../CustomPropertyCard.utils';
import { PropertyValueChip } from '../PropertyValueChip';
import { PickerDate } from './DatePropertyValue.interface';
import {
  DateParts,
  fromDateTimeEditState,
  toDateTimeEditState,
} from './DatePropertyValue.utils';

const DATE_CP = 'date-cp';
const TIME_CP = 'time-cp';

// @internationalized/date resolves to different patch versions in the app and
// in ui-core-components, so TypeScript sees two nominal DateValue types.

const toPickerDate = ({ year, month, day }: DateParts) =>
  new CalendarDate(year, month, day) as unknown as PickerDate;

const DatePropertyView = ({
  property,
  value,
  isCompact,
}: PropertyViewProps) => (
  <PropertyValueChip
    icon={getPropertyTypeMeta(property.propertyType.name).icon}
    isTruncated={isCompact}>
    {String(value)}
  </PropertyValueChip>
);

const DatePropertyEdit = ({
  property,
  value,
  isSaving,
  onSave,
  formId,
  onDirtyChange,
}: PropertyEditProps) => {
  const { t } = useTranslation();
  const typeName = property.propertyType.name ?? DATE_CP;
  const config = property.customPropertyConfig?.config;
  const [state, setState] = useState(() =>
    toDateTimeEditState(value, typeName, config)
  );
  const [isTimeIncomplete, setIsTimeIncomplete] = useState(false);
  const [timeError, setTimeError] = useState<string>();

  useReportDirty(state, onDirtyChange);

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    // A half-typed time commits nothing, which would otherwise save as midnight.
    if (isTimeIncomplete) {
      setTimeError(t('message.enter-a-complete-time'));

      return;
    }
    onSave(fromDateTimeEditState(state, typeName, config));
  };

  const handleIncompleteChange = useCallback((isIncomplete: boolean) => {
    setIsTimeIncomplete(isIncomplete);
    if (!isIncomplete) {
      setTimeError(undefined);
    }
  }, []);

  return (
    <form noValidate id={formId} onSubmit={handleSubmit}>
      <Box align="start" gap={3}>
        {typeName !== TIME_CP && (
          <div className="tw:min-w-0 tw:flex-1" data-testid="date-time-picker">
            <DatePicker
              aria-label={t('label.date')}
              isDisabled={isSaving}
              triggerVariant="input"
              value={state.date ? toPickerDate(state.date) : null}
              onChange={(date) =>
                setState((prev) => ({
                  ...prev,
                  date: date
                    ? { year: date.year, month: date.month, day: date.day }
                    : null,
                }))
              }
            />
          </div>
        )}
        {typeName !== DATE_CP && (
          <div className="tw:min-w-0 tw:flex-1" data-testid="time-picker">
            {/* Every supported time format stores seconds. */}
            <TimePicker
              aria-label={t('label.time')}
              granularity="second"
              hint={timeError}
              hourCycle={24}
              isDisabled={isSaving}
              isInvalid={Boolean(timeError)}
              value={state.time}
              onChange={(time) => setState((prev) => ({ ...prev, time }))}
              onIncompleteChange={handleIncompleteChange}
            />
          </div>
        )}
      </Box>
    </form>
  );
};

export const datePropertyRenderer: CustomPropertyRenderer = {
  View: DatePropertyView,
  Edit: DatePropertyEdit,
  getEmptyHint: (property, t) =>
    t('message.example-value', {
      value: formatCustomPropertyDateTime(
        DateTime.now(),
        property.propertyType.name ?? DATE_CP,
        property.customPropertyConfig?.config
      ),
    }),
};
