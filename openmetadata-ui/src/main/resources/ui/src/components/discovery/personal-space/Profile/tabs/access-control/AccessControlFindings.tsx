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
  Card,
  Dropdown,
  Typography,
} from '@openmetadata/ui-core-components';

import { ChevronDown } from '@openmetadata/ui-core-components/icons';
import { groupBy } from 'lodash';
import { useTranslation } from 'react-i18next';
import { Policy } from '../../../../../../generated/entity/policies/policy';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';

import { AccessControlView } from './AccessControl.types';
import { findings } from './AccessList.utils';

const descriptions = {
  'label.access-view-everything': 'message.access-finding-view',
  'label.access-bot-anyone': 'message.access-finding-bots',
  'label.access-certify': 'message.access-finding-certify',
} as const;

export function AccessControlFindings({
  items,
  onNavigate,
}: {
  items: ReturnType<typeof findings>;
  onNavigate: (view: AccessControlView) => void;
}) {
  const { t } = useTranslation();
  if (!items.length) {
    return null;
  }

  const open = (policy: Policy) =>
    onNavigate({
      type: 'policies-detail',
      fqn: policy.fullyQualifiedName ?? policy.name,
      name: getEntityName(policy),
    });
  const groups = groupBy(items, 'key');
  const action = t('label.access-open-policy');

  return (
    <Box className="tw:px-8 tw:pb-6" direction="col" gap={3}>
      <Box direction="col">
        <h3 className="tw:m-0 tw:flex tw:text-primary">
          <Typography size="text-md" weight="semibold">
            {t('label.access-worth-look')}
          </Typography>
        </h3>
        <Typography color="secondary" size="text-sm">
          {t('message.access-findings')}
        </Typography>
      </Box>
      <Card className="tw:divide-y tw:divide-secondary" variant="muted">
        {Object.entries(descriptions).map(([key, description]) => {
          const hits = groups[key];
          if (!hits?.length) {
            return null;
          }
          const title = t(key);
          const label = action + ' · ' + title;

          return (
            <Box
              align="center"
              className="tw:px-4 tw:py-3"
              data-testid={'finding-' + key.slice(6)}
              gap={4}
              key={key}
              wrap="wrap">
              <Box className="tw:min-w-0 tw:flex-1 tw:basis-72" direction="col">
                <Typography size="text-sm" weight="semibold">
                  {title}
                </Typography>
                <Box align="center" className="tw:gap-x-3" wrap="wrap">
                  <Typography color="secondary" size="text-sm">
                    {t(description)}
                  </Typography>
                  {hits.map(({ policy }) => (
                    <Button
                      color="link-color"
                      key={policy.id}
                      size="xs"
                      onPress={() => open(policy)}>
                      {getEntityName(policy)}
                    </Button>
                  ))}
                </Box>
              </Box>
              {hits.length === 1 ? (
                <Button
                  aria-label={label}
                  color="secondary"
                  size="sm"
                  onPress={() => open(hits[0].policy)}>
                  {action}
                </Button>
              ) : (
                <Dropdown.Root>
                  <Button
                    aria-label={label}
                    color="secondary"
                    iconTrailing={ChevronDown}
                    size="sm">
                    {action}
                  </Button>
                  <Dropdown.Popover className="tw:w-80" placement="bottom end">
                    <Dropdown.Menu aria-label={title} selectionMode="none">
                      {hits.map(({ policy }) => (
                        <Dropdown.Item
                          id={policy.id}
                          key={policy.id}
                          textValue={getEntityName(policy)}
                          onAction={() => open(policy)}>
                          {getEntityName(policy)}
                        </Dropdown.Item>
                      ))}
                    </Dropdown.Menu>
                  </Dropdown.Popover>
                </Dropdown.Root>
              )}
            </Box>
          );
        })}
      </Card>
    </Box>
  );
}
