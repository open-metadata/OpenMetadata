/*
 *  Copyright 2023 Collate.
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
  Button,
  Dialog,
  DialogTrigger,
  Input,
  Modal,
  ModalOverlay,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { Duration } from 'luxon';
import { FormEvent, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_DATA_PLACEHOLDER } from '../../../constants/constants';
import { showErrorToast } from '../../../utils/ToastUtils';
import { RetentionPeriodProps } from './RetentionPeriod.interface';
// Pluralize a duration component, e.g. pluralizeDurationUnit(2, 'year') => '2 years'
const pluralizeDurationUnit = (value: number, unit: string): string => {
  const pluralSuffix = value > 1 ? 's' : '';

  return value ? `${value} ${unit}${pluralSuffix}` : '';
};

const ISO_DURATION_REGEX =
  /^P(?!$)(\d+Y)?(\d+M)?(\d+W)?(\d+D)?(T(\d+H)?(\d+M)?(\d+S)?)?$/;

// Amounts in any locale's words, e.g. "1 year, 6 months", "1 Jahr und 6 Monate" or "30日、6ヶ月".
const UNIT_WORD = '\\p{L}[\\p{L}\\p{M}]*';
const DURATION_UNIT = `\\d+\\s*${UNIT_WORD}`;
const DURATION_SEPARATOR = `[\\s,、，]+(${UNIT_WORD}\\s+)?`;
const PLAIN_DURATION_REGEX = new RegExp(
  `^${DURATION_UNIT}(${DURATION_SEPARATOR}${DURATION_UNIT})*$`,
  'u'
);

/** Empty clears the period; anything else must read as a duration. */
export const isValidRetentionPeriod = (value = '') => {
  const trimmed = value.trim();

  return (
    trimmed === '' ||
    ISO_DURATION_REGEX.test(trimmed) ||
    PLAIN_DURATION_REGEX.test(trimmed)
  );
};

// Helper function to detect and format ISO 8601 duration
export const formatRetentionPeriod = (retentionPeriod: string | undefined) => {
  if (!retentionPeriod) {
    return NO_DATA_PLACEHOLDER;
  }

  // If it's not ISO, return the plain string
  if (!ISO_DURATION_REGEX.test(retentionPeriod)) {
    return retentionPeriod;
  }

  const duration = Duration.fromISO(retentionPeriod);

  const formattedDuration = [
    pluralizeDurationUnit(duration.years, 'year'),
    pluralizeDurationUnit(duration.months, 'month'),
    pluralizeDurationUnit(duration.weeks, 'week'),
    pluralizeDurationUnit(duration.days, 'day'),
    pluralizeDurationUnit(duration.hours, 'hour'),
    pluralizeDurationUnit(duration.minutes, 'minute'),
    pluralizeDurationUnit(duration.seconds, 'second'),
  ]
    .filter(Boolean)
    .join(' ');

  return formattedDuration || NO_DATA_PLACEHOLDER;
};
const RetentionPeriod = ({
  retentionPeriod,
  onUpdate,
  children,
}: RetentionPeriodProps) => {
  const { t } = useTranslation();
  const [value, setValue] = useState(retentionPeriod);
  const [isLoading, setIsLoading] = useState(false);
  const [isEdit, setIsEdit] = useState(false);
  const [isTouched, setIsTouched] = useState(false);
  const isValid = isValidRetentionPeriod(value);

  const onCancel = useCallback(() => setIsEdit(false), []);

  const handleOpenChange = (isOpen: boolean) => {
    setValue(retentionPeriod);
    setIsTouched(false);
    setIsEdit(isOpen);
  };

  const handleSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setIsTouched(true);
    if (!isValid) {
      return;
    }
    setIsLoading(true);
    try {
      // ponytail: an untouched empty field submits undefined, exactly as the
      // antd form did; drop the cast once DataAssetsHeader's
      // onUpdateRetentionPeriod accepts `value?: string` (the Table handler does).
      await onUpdate(value?.trim() as string);
      onCancel();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  };

  const editTitle = t('label.edit-entity', {
    entity: t('label.retention-period'),
  });

  return (
    <DialogTrigger isOpen={isEdit} onOpenChange={handleOpenChange}>
      {children}
      <ModalOverlay isDismissable={!isLoading}>
        <Modal>
          <Dialog
            data-testid="retention-period-modal"
            width={520}
            onClose={onCancel}>
            <Dialog.Header title={editTitle} />
            <Dialog.Content>
              <form
                className="tw:flex tw:flex-col tw:gap-4"
                data-testid="retention-period-form"
                id="retention-period-form"
                onSubmit={handleSubmit}>
                <Alert showIcon={false} variant="brand">
                  {t('message.retention-period-description')}
                </Alert>
                <Input
                  hint={t('message.retention-period-invalid')}
                  inputDataTestId="retention-period-input"
                  isInvalid={isTouched && !isValid}
                  label={t('label.retention-period')}
                  value={value ?? ''}
                  onBlur={() => setIsTouched(true)}
                  onChange={setValue}
                />
              </form>
            </Dialog.Content>
            <Dialog.Footer className="tw:mt-3 tw:sm:mt-3">
              <Button
                color="secondary"
                data-testid="cancel-button"
                isDisabled={isLoading}
                size="md"
                onPress={onCancel}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary"
                data-testid="save-button"
                form="retention-period-form"
                isDisabled={!isValid}
                isLoading={isLoading}
                size="md"
                type="submit">
                {t('label.save')}
              </Button>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </DialogTrigger>
  );
};

export default RetentionPeriod;
