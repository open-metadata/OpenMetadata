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

import { Box, Toggle, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import {
  AccessPrincipal,
  AccessWhatIf,
} from '../../../../../../generated/api/permissions/accessEvaluation';

interface DebuggerWhatIfProps {
  principal: AccessPrincipal;
  displayName: string;
  value: AccessWhatIf;
  onChange: (changes: AccessWhatIf) => void;
}

export function DebuggerWhatIf({
  principal,
  displayName,
  value,
  onChange,
}: DebuggerWhatIfProps) {
  const { t } = useTranslation();
  const change = (key: keyof AccessWhatIf, enabled: boolean) => {
    const next = { ...value };
    if (!enabled) {
      delete next[key];
    } else if (key === 'owners') {
      next.owners = [principal];
    } else {
      next[key] = [];
    }
    onChange(next);
  };

  return (
    <Box
      className="tw:w-72 tw:max-w-full tw:shrink-0"
      data-testid="debugger-what-if"
      direction="col"
      gap={4}>
      <Box direction="col">
        <h3 className="tw:m-0 tw:flex tw:text-primary">
          <Typography size="text-md" weight="semibold">
            {t('label.debug-what-if')}
          </Typography>
        </h3>
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('label.debug-transient')}
        </Typography>
      </Box>
      <Toggle
        isSelected={!!value.owners}
        label={t('label.debug-owned', { name: displayName })}
        size="sm"
        onChange={(enabled) => change('owners', enabled)}
      />
      <Toggle
        isSelected={!!value.tags}
        label={t('label.debug-no-tags')}
        size="sm"
        onChange={(enabled) => change('tags', enabled)}
      />
      {principal.type === 'user' && (
        <Toggle
          isSelected={!!value.domains}
          label={t('label.debug-no-domains')}
          size="sm"
          onChange={(enabled) => change('domains', enabled)}
        />
      )}
    </Box>
  );
}
