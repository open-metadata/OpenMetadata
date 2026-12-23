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

import { SlideoutMenu } from '@openmetadata/ui-core-components';
import { isUndefined } from 'lodash';
import { FC, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useDrawerFooter } from '../../components/common/atoms/drawer/useDrawerFooter';
import { useDrawerHeader } from '../../components/common/atoms/drawer/useDrawerHeader';
import { ProviderType } from '../../generated/api/classification/createTag';
import TagsForm from './TagsForm';
import { TagFormDrawerProps } from './TagsPage.interface';

const TagFormDrawer: FC<TagFormDrawerProps> = ({
  open,
  editTag,
  form,
  isTier,
  isLoading,
  permissions,
  isParentAutoClassificationEnabled,
  tagsFormHeader,
  onClose,
  onSubmit,
}) => {
  const { t } = useTranslation();
  const submitRef = useRef<() => void>(() => void 0);

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (!isOpen) {
        onClose();
      }
    },
    [onClose]
  );

  const { drawerHeader } = useDrawerHeader({
    title: tagsFormHeader,
    onClose,
  });

  const { drawerFooter } = useDrawerFooter({
    secondaryButton: {
      label: t('label.cancel'),
      color: 'tertiary',
      testId: 'cancel-button',
      onClick: onClose,
    },
    primaryButton: {
      label: t('label.save'),
      loading: isLoading,
      testId: 'save-button',
      onClick: () => submitRef.current(),
    },
  });

  return (
    <SlideoutMenu
      className="tw:z-999"
      data-testid="tag-form-drawer"
      isOpen={open}
      variant="floating"
      width="40%"
      onOpenChange={handleOpenChange}>
      {drawerHeader}
      <SlideoutMenu.Content>
        <TagsForm
          form={form}
          initialValues={editTag}
          isEditing={!isUndefined(editTag)}
          isParentAutoClassificationEnabled={isParentAutoClassificationEnabled}
          isSystemTag={editTag?.provider === ProviderType.System}
          isTier={isTier}
          key={editTag?.id ?? 'new-tag'}
          permissions={permissions}
          submitRef={submitRef}
          onSubmit={onSubmit}
        />
      </SlideoutMenu.Content>
      {drawerFooter}
    </SlideoutMenu>
  );
};

export default TagFormDrawer;
