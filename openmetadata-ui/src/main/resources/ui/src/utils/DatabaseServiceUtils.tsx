/*
 *  Copyright 2022 Collate.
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

import { Download01, Upload01 } from '@openmetadata/ui-core-components/icons';
import type { NavigateFunction } from 'react-router-dom';
import { ManageButtonItemLabel } from '../components/common/ManageButtonContentItem/ManageButtonContentItem.component';
import type { ExportData } from '../components/Entity/EntityExportModalProvider/EntityExportModalProvider.interface';
import { ExportTypes } from '../constants/Export.constants';
import type { OperationPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../enums/entity.enum';
import { exportServiceDetailsInCSV } from '../rest/serviceAPI';
import { getEntityImportPath } from './EntityPureUtils';
import { t } from './i18next/LocalUtil';
import { getDerivedPermissionFlags } from './PermissionDerivation';

// What the CSV of a service lists: a database service's databases, every other service's assets.
const getServiceCsvSubject = (serviceEntityType: EntityType) =>
  serviceEntityType === EntityType.DATABASE_SERVICE
    ? t('label.entity-service', { entity: t('label.database') })
    : t('label.asset-plural');

/** Import and export menu items for any service with a CSV (SERVICE_ENTITY_TYPES_WITH_CSV). */
export const ExtraServiceDropdownOptions = (
  serviceEntityType: EntityType,
  fqn: string,
  permission: OperationPermission,
  deleted: boolean,
  navigate: NavigateFunction,
  showModal: (data: ExportData) => void
) => {
  const { canEditAll, canViewAll } = getDerivedPermissionFlags(
    permission,
    deleted
  );
  const subject = getServiceCsvSubject(serviceEntityType);

  return [
    ...(canEditAll
      ? [
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.import-entity-help', {
                  entity: subject,
                })}
                icon={Upload01}
                id="import-button"
                name={t('label.import')}
              />
            ),
            key: 'import-button',
            onClick: () =>
              navigate(getEntityImportPath(serviceEntityType, fqn)),
          },
        ]
      : []),
    ...(canViewAll && !deleted
      ? [
          {
            label: (
              <ManageButtonItemLabel
                description={t('message.export-entity-help', {
                  entity: subject,
                })}
                icon={Download01}
                id="export-button"
                name={t('label.export')}
              />
            ),
            key: 'export-button',
            onClick: () =>
              showModal({
                name: fqn,
                onExport: (name: string, params?: { recursive?: boolean }) =>
                  exportServiceDetailsInCSV(serviceEntityType, name, params),
                exportTypes: [ExportTypes.CSV],
              }),
          },
        ]
      : []),
  ];
};

export const ExtraDatabaseServiceDropdownOptions = (
  fqn: string,
  permission: OperationPermission,
  deleted: boolean,
  navigate: NavigateFunction,
  showModal: (data: ExportData) => void
) =>
  ExtraServiceDropdownOptions(
    EntityType.DATABASE_SERVICE,
    fqn,
    permission,
    deleted,
    navigate,
    showModal
  );
