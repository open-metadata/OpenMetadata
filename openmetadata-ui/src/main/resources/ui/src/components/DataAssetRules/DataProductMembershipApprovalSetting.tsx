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

import { Toggle } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { useApplicationStore } from '../../hooks/useApplicationStore';

interface Props {
  enabled?: boolean;
  isSaving: boolean;
  onChange: (enabled: boolean) => Promise<void>;
}

export default function DataProductMembershipApprovalSetting({
  enabled,
  isSaving,
  onChange,
}: Readonly<Props>) {
  const { t } = useTranslation();
  const isAdmin = useApplicationStore((state) => state.currentUser?.isAdmin);

  return (
    <Toggle
      aria-label={t('label.require-data-product-membership-approval')}
      isDisabled={!isAdmin || isSaving || enabled === undefined}
      isSelected={enabled === true}
      size="sm"
      onChange={(value) => {
        onChange(value).catch(() => undefined);
      }}
    />
  );
}
