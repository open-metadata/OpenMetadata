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

import { Toggle } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  getRbacPreferences,
  setPolicyEnforcement,
} from '../../../../../../../rest/rbacPreferencesAPI';
import { showErrorToast } from '../../../../../../../utils/ToastUtils';

interface SearchPolicyEnforcementToggleProps {
  className?: string;
  isDisabled?: boolean;
}

/** "Enable Roles & Policies in Search", stored in RBAC preferences rather than search settings. */
const SearchPolicyEnforcementToggle = ({
  className,
  isDisabled = false,
}: SearchPolicyEnforcementToggleProps) => {
  const { t } = useTranslation();
  const [enabled, setEnabled] = useState<boolean>();
  const [isSaving, setIsSaving] = useState(false);

  useEffect(() => {
    getRbacPreferences()
      .then((preferences) =>
        setEnabled(Boolean(preferences.policyEnforcement?.search?.enabled))
      )
      .catch((error: AxiosError) => showErrorToast(error));
  }, []);

  const handleChange = async (next: boolean) => {
    setIsSaving(true);
    try {
      const preferences = await setPolicyEnforcement('search', next);
      setEnabled(Boolean(preferences.policyEnforcement?.search?.enabled));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  return (
    <Toggle
      aria-label={t('label.enable-roles-polices-in-search')}
      className={className}
      data-testid="enable-roles-polices-in-search-switch"
      isDisabled={isDisabled || isSaving || enabled === undefined}
      isSelected={Boolean(enabled)}
      onChange={handleChange}
    />
  );
};

export default SearchPolicyEnforcementToggle;
