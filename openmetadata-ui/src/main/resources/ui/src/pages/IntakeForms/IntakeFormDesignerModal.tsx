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
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import { useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useDrawerFooter } from '../../components/common/atoms/drawer/useDrawerFooter';
import { useDrawerHeader } from '../../components/common/atoms/drawer/useDrawerHeader';
import DeprecatedFeatureBadge from '../../components/common/DeprecatedFeatureBadge/DeprecatedFeatureBadge';
import { ENTITY_TYPE_LABEL_KEYS } from '../../utils/IntakeFormUtils';
import IntakeFormDesignerBody, {
  IntakeFormDesignerBodyHandle,
} from './IntakeFormDesignerBody';
import { IntakeFormDesignerModalProps } from './IntakeFormDesignerModal.interface';

const IntakeFormDesignerModal = ({
  open,
  entityType,
  initialValue,
  onCancel,
  onSubmit,
}: IntakeFormDesignerModalProps) => {
  const { t } = useTranslation();
  const bodyRef = useRef<IntakeFormDesignerBodyHandle>(null);

  const title = initialValue?.id
    ? t('label.edit-entity', {
        entity: t('label.entity-intake-form', {
          entity: t(ENTITY_TYPE_LABEL_KEYS[entityType]),
        }),
      })
    : t('label.add-entity', {
        entity: t('label.entity-intake-form', {
          entity: t(ENTITY_TYPE_LABEL_KEYS[entityType]),
        }),
      });

  const { drawerHeader } = useDrawerHeader({
    title: (
      <Box align="center" gap={2}>
        <Typography as="h4" size="text-md" weight="medium">
          {title}
        </Typography>
        <DeprecatedFeatureBadge
          description={t('message.intake-form-deprecated')}
          featureName={t('label.intake-form-plural')}
        />
      </Box>
    ),
    subtitle: t('message.intake-form-drawer-subtitle', {
      entity: t(ENTITY_TYPE_LABEL_KEYS[entityType]),
    }),
    onClose: onCancel,
  });

  const { drawerFooter } = useDrawerFooter({
    secondaryButton: {
      label: t('label.cancel'),
      color: 'tertiary',
      testId: 'intake-form-cancel',
      onClick: onCancel,
    },
    primaryButton: {
      label: initialValue?.id ? t('label.save') : t('label.create'),
      testId: 'intake-form-submit',
      onClick: () => bodyRef.current?.submit(),
    },
  });

  return (
    <SlideoutMenu
      aria-label={title}
      className="tw:z-9999"
      isOpen={open}
      variant="floating"
      width="75%"
      onOpenChange={(isOpenState) => {
        if (!isOpenState) {
          onCancel();
        }
      }}>
      {drawerHeader}
      {/* The designer body, shared with the Governance tab, pads its sides and bottom. */}
      <SlideoutMenu.Content
        className="tw:p-0 tw:pt-6 tw:md:px-0"
        data-testid="intake-form-designer-modal">
        <IntakeFormDesignerBody
          entityType={entityType}
          initialValue={initialValue}
          open={open}
          ref={bodyRef}
          onSubmit={onSubmit}
        />
      </SlideoutMenu.Content>
      {drawerFooter}
    </SlideoutMenu>
  );
};

export default IntakeFormDesignerModal;
