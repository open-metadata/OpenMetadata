/*
 *  Copyright 2024 Collate.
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
import { ButtonUtility, Typography } from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';

import { AxiosError } from 'axios';
import { isEmpty, isString } from 'lodash';
import React, { ReactNode, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getReadableColumnName } from '../../../utils/EntityNameUtils';
import { getEntityDetailsUrl } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import EntityNameModal from '../../Modals/EntityNameModal/EntityNameModal.component';
import { EntityName } from '../../Modals/EntityNameModal/EntityNameModal.interface';
import CopyButton from '../CopyButton/CopyButton';
import { DisplayNameProps } from './DisplayName.interface';

interface DisplayNamePropsWithParent extends DisplayNameProps {
  parentEntityFqn?: string;
}

// A name passed as JSX already carries its own markup, such as a search highlight
const toReadableName = (name: ReactNode) =>
  isString(name) ? getReadableColumnName(name) : name;

const DisplayName: React.FC<DisplayNamePropsWithParent> = ({
  id,
  name,
  displayName,
  entityName,
  entityDisplayName,
  onEditDisplayName,
  link,
  allowRename,
  hasEditPermission = false,
  entityType,
}) => {
  const { t } = useTranslation();

  const [isDisplayNameEditing, setIsDisplayNameEditing] = useState(false);

  const handleDisplayNameUpdate = async (data: EntityName) => {
    setIsDisplayNameEditing(true);
    try {
      await onEditDisplayName?.(data, id);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsDisplayNameEditing(false);
    }
  };

  // function to render text with optional link
  const renderNameWithOptionalLink = (displayText: ReactNode) => {
    return link ? (
      <Link className="break-word" data-testid={name} to={link}>
        {displayText}
      </Link>
    ) : (
      <span className="break-word" data-testid={name}>
        {displayText}
      </span>
    );
  };

  const readableName = toReadableName(name);

  const renderMainContent = useMemo(() => {
    if (isEmpty(displayName)) {
      return renderNameWithOptionalLink(readableName);
    }

    // Show both name and displayName when displayName exists
    return (
      <>
        {renderNameWithOptionalLink(readableName)}
        <Typography
          className="d-block break-word"
          data-testid="column-display-name">
          {renderNameWithOptionalLink(displayName)}
        </Typography>
      </>
    );
  }, [displayName, readableName, renderNameWithOptionalLink]);

  return (
    <div
      className="d-inline-flex flex-column hover-icon-group vertical-align-inherit"
      style={{ maxWidth: '80%' }}>
      <div className="d-inline-flex items-start gap-1 flex-column">
        <Typography
          className="m-b-0 d-block text-link-color"
          data-testid="column-name">
          {renderMainContent}
        </Typography>

        <div className="d-flex items-center gap-2">
          {hasEditPermission ? (
            <ButtonUtility
              className="hover-cell-icon"
              data-testid="edit-displayName-button"
              icon={Edit01}
              size="xs"
              tooltip={t('label.edit')}
              onClick={() => setIsDisplayNameEditing(true)}
            />
          ) : null}

          {entityType && id && (
            <CopyButton
              className="hover-cell-icon"
              isDisabled={!id}
              size="xs"
              testId="copy-column-link-button"
              value={getEntityDetailsUrl(entityType, id ?? '')}
            />
          )}
        </div>
      </div>
      {isDisplayNameEditing && (
        <EntityNameModal
          allowRename={allowRename}
          entity={{
            // Prefer the raw `entityName` (e.g. `record.name`) for seeding the
            // modal — `name` may be a search-highlight ReactNode that
            // `EntityNameModal` (whose `name` is a required, possibly-disabled
            // string) cannot consume, which would seed `''` and block Save.
            name: entityName ?? (isString(name) ? name : ''),
            displayName:
              entityDisplayName ??
              (isString(displayName) ? displayName : undefined),
          }}
          title={t('label.edit-entity', {
            entity: t('label.display-name'),
          })}
          visible={isDisplayNameEditing}
          onCancel={() => setIsDisplayNameEditing(false)}
          onSave={handleDisplayNameUpdate}
        />
      )}
    </div>
  );
};

export default DisplayName;
