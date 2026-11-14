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
import { BadgeWithDot } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { BusinessProcessSearchSource } from '../../../../interface/search.interface';
import { revisionLabel } from '../../../../utils/BpmnDocumentUtils';
import { statusOf } from './BusinessProcessListPage.utils';

const BusinessProcessStatusBadge = ({
  row,
}: {
  row: BusinessProcessSearchSource;
}) => {
  const { t } = useTranslation();
  const status = statusOf(row);
  const label = {
    draft: t('label.draft'),
    unpublishedChanges: t('label.unpublished-changes'),
    published: t('label.published-version', {
      version: revisionLabel(row.revision),
    }),
  }[status];
  const color = {
    draft: 'gray',
    unpublishedChanges: 'warning',
    published: 'success',
  }[status] as 'gray' | 'warning' | 'success';

  return (
    <BadgeWithDot color={color} size="sm" type="pill-color">
      {label}
    </BadgeWithDot>
  );
};

export default BusinessProcessStatusBadge;
