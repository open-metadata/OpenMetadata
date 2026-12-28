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
  Checkbox,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import { groupBy } from 'lodash';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Rule } from '../../../../../../generated/entity/policies/policy';
import { getEntityNameLabel } from '../../../../../../utils/EntityNameUtils';
import { anyAsset } from './RuleStorage.utils';

interface RuleAssetTypesProps {
  types: string[];
  rule: Rule;
  excluded: string[];
  multiple: boolean;
  saved: boolean;
  onChange: (types: string[]) => void;
}

function typeGroup(type: string) {
  if (type.endsWith('Service')) {
    return 'label.service-plural';
  }
  if (/^(user|team|bot|persona|role|policy)$/.test(type)) {
    return 'label.identity-and-access';
  }
  if (/^(glossary|tag|classification|domain|dataProduct)/.test(type)) {
    return 'label.governance';
  }
  if (/^(test|dataQuality)/.test(type)) {
    return 'label.data-quality';
  }
  if (/^(ingestion|workflow|application)/.test(type)) {
    return 'label.automation';
  }

  return 'label.data-asset-plural';
}

export function RuleAssetTypes({
  types,
  rule,
  excluded,
  multiple,
  saved,
  onChange,
}: RuleAssetTypesProps) {
  const { t } = useTranslation();
  const [search, setSearch] = useState('');
  const any = anyAsset(rule);
  const selected = rule.resources;
  const available = [...new Set([...types, ...selected])].filter(
    (type) => !excluded.includes(type) && type.toLowerCase() !== 'all'
  );
  const groups = groupBy(
    available.filter((type) =>
      (type + ' ' + getEntityNameLabel(type))
        .toLowerCase()
        .includes(search.toLowerCase())
    ),
    typeGroup
  );

  return (
    <Box direction="col" gap={2}>
      <Checkbox
        isDisabled={multiple}
        isSelected={any}
        label={t('label.all-asset-plural')}
        onChange={(checked) => onChange(checked ? ['all'] : [])}
      />
      {!any && (
        <>
          <Input
            aria-label={t('label.asset-type')}
            placeholder={t('label.search-entity', {
              entity: t('label.asset-type'),
            })}
            value={search}
            onChange={setSearch}
          />
          {saved &&
            available.some(
              (type) =>
                !selected.includes(type) &&
                selected.some((item) => typeGroup(type) === typeGroup(item))
            ) && (
              <Typography className="tw:text-tertiary" size="text-xs">
                {t('label.access-new-types')}
              </Typography>
            )}
          <Box
            className="tw:max-h-64 tw:overflow-y-auto"
            direction="col"
            gap={3}>
            {Object.entries(groups).map(([key, items]) => {
              const count = items.filter((item) =>
                selected.includes(item)
              ).length;

              return (
                <Box direction="col" gap={2} key={key}>
                  <Checkbox
                    isIndeterminate={count > 0 && count < items.length}
                    isSelected={count === items.length}
                    label={t(key)}
                    onChange={(checked) =>
                      onChange(
                        checked
                          ? [...new Set([...selected, ...items])]
                          : selected.filter((item) => !items.includes(item))
                      )
                    }
                  />
                  <Box className="tw:pl-5" gap={3} wrap="wrap">
                    {items.map((type) => (
                      <Checkbox
                        isSelected={selected.includes(type)}
                        key={type}
                        label={getEntityNameLabel(type) || type}
                        onChange={(checked) =>
                          onChange(
                            checked
                              ? [...selected, type]
                              : selected.filter((item) => item !== type)
                          )
                        }
                      />
                    ))}
                  </Box>
                </Box>
              );
            })}
          </Box>
        </>
      )}
    </Box>
  );
}
