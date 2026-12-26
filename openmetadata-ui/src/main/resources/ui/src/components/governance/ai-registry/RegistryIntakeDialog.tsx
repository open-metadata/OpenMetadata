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
  Box,
  Dialog,
  Modal,
  ModalOverlay,
  ProgressSteps,
  Typography,
} from '@openmetadata/ui-core-components';
import { ReactNode, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import { REGISTRY_TYPE_STYLES } from './RegistryAssetForm.constants';

export default function RegistryIntakeDialog({
  kind,
  title,
  steps,
  step,
  busy,
  onClose,
  footer,
  children,
}: {
  kind: RegistryAssetType | 'agent';
  title: string;
  /** Step labels; none on the screen shown after sending. */
  steps: string[];
  step: number;
  busy: boolean;
  onClose: () => void;
  footer?: ReactNode;
  children: ReactNode;
}) {
  const { t } = useTranslation();
  const body = useRef<HTMLDivElement>(null);
  const previousStep = useRef(step);
  const { icon: Icon, className } = REGISTRY_TYPE_STYLES[kind];
  useLayoutEffect(() => {
    if (step !== previousStep.current) {
      // The pressed button unmounts; parking focus here stops react-aria moving it
      // into the first field, which would open that field's search list.
      body.current?.focus({ preventScroll: true });
      body.current?.parentElement?.scrollTo({ top: 0 });
      previousStep.current = step;
    }
  }, [step]);

  return (
    <ModalOverlay
      isOpen
      isDismissable={!busy}
      onOpenChange={(open) => !open && onClose()}>
      <Modal>
        <Dialog
          showCloseButton
          aria-label={title}
          data-testid="registry-asset-form"
          dividers="scroll"
          width={760}
          onClose={onClose}>
          <Dialog.Header>
            <Box direction="col" gap={5}>
              <Box align="center" gap={3}>
                <span
                  className={`tw:grid tw:size-10 tw:shrink-0 tw:place-items-center tw:rounded-lg ${className}`}>
                  <Icon aria-hidden="true" className="tw:size-5" />
                </span>
                <Box className="tw:min-w-0" direction="col">
                  <Typography
                    as="h2"
                    className="not-prose tw:m-0"
                    size="text-md"
                    weight="semibold">
                    {title}
                  </Typography>
                  <Typography color="secondary" size="text-xs">
                    {t(`message.registry-type-description-${kind}`)}
                  </Typography>
                </Box>
              </Box>
              {steps.length > 0 && (
                <ProgressSteps
                  currentStep={step}
                  labelPlacement="attach"
                  size="sm"
                  steps={steps.map((label) => ({
                    id: label,
                    title: t(`label.${label}`),
                  }))}
                  type="number"
                />
              )}
            </Box>
          </Dialog.Header>
          <Dialog.Content>
            <Box
              className="tw:outline-hidden"
              direction="col"
              gap={5}
              ref={body}
              tabIndex={-1}>
              {children}
            </Box>
          </Dialog.Content>
          {footer && <Dialog.Footer>{footer}</Dialog.Footer>}
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}
