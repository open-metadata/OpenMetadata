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
import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import { ArrowLeft, ArrowRight } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';

export interface RegistryIntakeFooterProps {
  busy: boolean;
  /** Fields on this step that failed validation. */
  errorCount: number;
  onBack?: () => void;
  /** Set on every step before Review. */
  next?: { disabled: boolean; onPress: () => void };
  /** Saves without asking for review: "Save" when editing, "Save as draft" when adding. */
  save?: { editing: boolean; disabled: boolean; onPress: () => void };
  submit?: { failed: boolean; disabled: boolean; onPress: () => void };
}

export default function RegistryIntakeFooter({
  busy,
  errorCount,
  onBack,
  next,
  save,
  submit,
}: RegistryIntakeFooterProps) {
  const { t } = useTranslation();

  return (
    <>
      {onBack && (
        <Button
          color="secondary"
          iconLeading={ArrowLeft}
          isDisabled={busy}
          onPress={onBack}>
          {t('label.back')}
        </Button>
      )}
      {errorCount > 0 && (
        <Typography
          aria-live="polite"
          className="tw:self-center"
          color="danger"
          size="text-sm">
          {t('message.registry-fields-need-attention', { count: errorCount })}
        </Typography>
      )}
      <Box className="tw:ml-auto" gap={3}>
        {next && (
          <Button
            iconTrailing={ArrowRight}
            isDisabled={next.disabled}
            onPress={next.onPress}>
            {t('label.continue-intake')}
          </Button>
        )}
        {save && (
          <Button
            color={save.editing ? 'primary' : 'secondary'}
            isDisabled={save.disabled || busy}
            onPress={save.onPress}>
            {t(save.editing ? 'label.save' : 'label.save-as-draft')}
          </Button>
        )}
        {submit && (
          <Button
            isDisabled={submit.disabled}
            isLoading={busy}
            onPress={submit.onPress}>
            {t(submit.failed ? 'label.try-again' : 'label.submit-for-review')}
          </Button>
        )}
      </Box>
    </>
  );
}
