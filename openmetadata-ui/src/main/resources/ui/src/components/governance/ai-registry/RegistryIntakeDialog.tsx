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
import { ShieldTick } from '@openmetadata/ui-core-components/icons';
import { ReactNode, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import './RegistryAssetForm.css';

export default function RegistryIntakeDialog({
  title,
  steps,
  step,
  busy,
  registrationReview,
  onClose,
  footer,
  children,
  message,
}: {
  title: string;
  steps: string[];
  step: number;
  busy: boolean;
  registrationReview: boolean;
  onClose: () => void;
  footer: ReactNode;
  children: ReactNode;
  message?: string;
}) {
  const { t } = useTranslation();
  const heading = useRef<HTMLElement>(null);
  const previousStep = useRef(step);
  const readyToSubmit = registrationReview && steps[step] === 'review';
  const sectionTitle =
    step === 0 ? 'label.identify-ai-asset' : `label.${steps[step]}`;
  useLayoutEffect(() => {
    if (step !== previousStep.current) {
      heading.current?.focus({ preventScroll: true });
      heading.current?.closest('.registry-intake-body')?.scrollTo({ top: 0 });
      previousStep.current = step;
    }
  }, [step]);
  const onOpenChange = (open: boolean) => {
    if (!open) {
      onClose();
    }
  };

  return (
    <ModalOverlay
      isOpen
      className="registry-intake-overlay tw:bg-slate-900/45 tw:dark:bg-overlay/45"
      isDismissable={!busy}
      onOpenChange={onOpenChange}>
      <Modal>
        <Dialog
          showCloseButton
          aria-label={title}
          data-testid="registry-asset-form"
          panelClassName="registry-intake-panel"
          width={900}
          onClose={onClose}>
          <Dialog.Header className="registry-intake-header">
            <Box align="center" gap={3}>
              <span className="registry-intake-shield">
                <ShieldTick aria-hidden="true" />
              </span>
              <Box direction="col">
                <Typography as="h2" size="text-md" weight="bold">
                  {title}
                </Typography>
                <Typography color="secondary" size="text-xs">
                  {t('message.registry-intake-description')}
                </Typography>
              </Box>
            </Box>
          </Dialog.Header>
          <ProgressSteps
            className="registry-intake-steps"
            currentStep={step}
            labelPlacement="attach"
            size="sm"
            steps={steps.map((label) => ({
              id: label,
              title: t(
                registrationReview && label === 'review'
                  ? 'label.submit-for-approval'
                  : `label.${label}`
              ),
            }))}
            type="number"
          />
          <Dialog.Content className="registry-intake-body">
            <Box direction="col" gap={1}>
              <Typography
                as="h3"
                ref={heading}
                size="text-md"
                tabIndex={-1}
                weight="bold">
                {t(readyToSubmit ? 'label.ready-to-submit' : sectionTitle)}
              </Typography>
              <Typography color="secondary" size="text-sm">
                {t(
                  readyToSubmit
                    ? 'message.registry-review-assigned'
                    : `message.registry-step-${steps[step]}`
                )}
              </Typography>
            </Box>
            {children}
            {message && (
              <Typography aria-live="polite" color="secondary" size="text-sm">
                {message}
              </Typography>
            )}
          </Dialog.Content>
          <Dialog.Footer className="registry-intake-footer">
            {footer}
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
}
