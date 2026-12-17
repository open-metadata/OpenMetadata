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
  Button,
  Dialog,
  Dropdown,
  FeaturedIcon,
  Modal,
  ModalOverlay,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { ArrowRight } from '@openmetadata/ui-core-components/icons';
import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { getEntityStatusClass } from '../../../utils/EntityStatusUtils';
import { stageKey } from '../../../utils/governance/lifecycle/LifecycleRequest.utils';
import StatusBadge from '../../common/StatusBadge/StatusBadge.component';
import {
  DEFAULT_STAGE_REQUEST_ICON,
  STAGE_MENU_CLASS,
  STAGE_REQUEST_ICON,
  STAGE_REQUEST_TITLE,
  STAGE_TRIGGER_CLASS,
  STATUS_REQUEST_MODAL_WIDTH,
} from './EntityStageBadge.constants';
import { StagePill } from './StagePill';

export interface StatusRequestModalProps {
  /** Stages the asset's lifecycle offers on request. */
  stages: EntityStatus[];
  /** The asset's stage now, shown read-only beside the one requested. */
  currentStage: EntityStatus;
  initialStage: EntityStatus;
  /** The asset's display name, as the title names it. */
  entityName?: string;
  onCancel: () => void;
  /** Resolves true once the request exists, which closes the dialog. */
  onSubmit: (stage: EntityStatus, reason: string) => Promise<boolean>;
}

/** Asks the asset's lifecycle approvers to move it to a stage they offer on request. */
export const StatusRequestModal = ({
  stages,
  currentStage,
  initialStage,
  entityName,
  onCancel,
  onSubmit,
}: StatusRequestModalProps) => {
  const { t } = useTranslation();
  const [stage, setStage] = useState<EntityStatus>(initialStage);
  const [reason, setReason] = useState('');
  const [isSubmitting, setIsSubmitting] = useState(false);
  const titleId = useId();
  const entity = entityName || t('label.this-asset');
  const titleKey = STAGE_REQUEST_TITLE[stage];
  const title = titleKey
    ? t(titleKey, { entity })
    : t('message.request-to-move-entity-to-stage', { entity, stage });

  const submit = async () => {
    setIsSubmitting(true);
    const raised = await onSubmit(stage, reason.trim());
    setIsSubmitting(false);
    if (raised) {
      onCancel();
    }
  };

  return (
    <ModalOverlay
      isOpen
      isDismissable={!isSubmitting}
      onOpenChange={(isOpen) => !isOpen && onCancel()}>
      <Modal>
        <Dialog
          aria-labelledby={titleId}
          data-testid="status-request-modal"
          dividers="scroll"
          width={STATUS_REQUEST_MODAL_WIDTH}
          onClose={onCancel}>
          <Dialog.Header>
            <Box direction="col" gap={4}>
              <FeaturedIcon
                color="gray"
                icon={STAGE_REQUEST_ICON[stage] ?? DEFAULT_STAGE_REQUEST_ICON}
                size="lg"
              />
              <Box direction="col" gap={1}>
                <Typography
                  as="h5"
                  className="tw:m-0"
                  data-testid="status-request-title"
                  id={titleId}
                  size="text-lg"
                  weight="semibold">
                  {title}
                </Typography>
                <Typography
                  as="p"
                  className="tw:m-0"
                  color="secondary"
                  data-testid="status-request-subtitle"
                  size="text-sm">
                  {t('message.status-request-stays-until-approved', {
                    stage: currentStage,
                  })}
                </Typography>
              </Box>
            </Box>
          </Dialog.Header>
          <Dialog.Content>
            <div className="tw:flex tw:items-center tw:gap-3">
              <StatusBadge
                dataTestId="status-request-current-stage"
                label={currentStage}
                status={getEntityStatusClass(currentStage)}
              />
              <ArrowRight
                aria-hidden="true"
                className="tw:size-4 tw:shrink-0 tw:text-quaternary"
              />
              <Dropdown.Root>
                <Button
                  noTextPadding
                  aria-label={t('label.new-entity', {
                    entity: t('label.status'),
                  })}
                  className={STAGE_TRIGGER_CLASS}
                  color="tertiary"
                  data-testid="status-request-stage"
                  size="sm">
                  <StagePill
                    icon={
                      STAGE_REQUEST_ICON[stage] ?? DEFAULT_STAGE_REQUEST_ICON
                    }
                    status={getEntityStatusClass(stage)}>
                    {stage}
                  </StagePill>
                </Button>
                <Dropdown.Popover
                  className={STAGE_MENU_CLASS}
                  placement="bottom start">
                  <Dropdown.Menu
                    data-testid="status-request-stage-menu"
                    selectedKeys={[stage]}
                    onAction={(key) => setStage(key as EntityStatus)}>
                    {stages.map((option) => (
                      <Dropdown.Item
                        data-testid={`status-request-stage-${stageKey(option)}`}
                        icon={
                          STAGE_REQUEST_ICON[option] ??
                          DEFAULT_STAGE_REQUEST_ICON
                        }
                        id={option}
                        key={option}
                        label={option}
                      />
                    ))}
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
            </div>
            <TextArea
              isRequired
              data-testid="status-request-reason"
              label={t('label.reason')}
              placeholder={t('message.status-request-reason-placeholder')}
              rows={4}
              value={reason}
              onChange={setReason}
            />
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              data-testid="status-request-cancel"
              isDisabled={isSubmitting}
              size="md"
              onPress={onCancel}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="status-request-submit"
              isDisabled={reason.trim() === ''}
              isLoading={isSubmitting}
              size="md"
              onPress={submit}>
              {t('label.submit')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};
