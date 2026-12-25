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
  Badge,
  Box,
  Button,
  Typography,
} from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import type {
  Group,
  GroupCount,
  ImpactResult,
} from '../../../generated/api/lineage/lineageAnswer';
import { ImpactGroup } from '../../../generated/api/lineage/lineageQuery';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getGroupOptions, getResultLabels } from './ImpactAnalysis.constants';
import type { ChosenGroup, ImpactOptions } from './ImpactAnalysis.types';

/** More groups than this push the rows off the screen. The rest are counted. */
const MAX_GROUPS_SHOWN = 12;

interface ImpactGroupsProps {
  group: Group;
  options: ImpactOptions;
  onChange: (changes: Partial<ImpactOptions>) => void;
}

const GroupButton = ({
  count: { value = '', label = value, assets = 0 },
  field,
  onChoose,
}: {
  count: GroupCount;
  /** Not set for a group that rows cannot be narrowed to. */
  field?: string;
  onChoose: (group: ChosenGroup) => void;
}) => {
  const text = `${label} ${assets.toLocaleString()}`;

  return field ? (
    <Button
      color="tertiary"
      data-testid={`impact-group-${value}`}
      size="sm"
      onClick={() => onChoose({ field, value, label })}>
      {text}
    </Button>
  ) : (
    <Badge color="gray" size="sm">
      {text}
    </Badge>
  );
};

/** The server names types and results by their value; owners, domains and the like by their name. */
const getCountLabel = (
  { value = '', label = value }: GroupCount,
  by: ImpactGroup,
  t: TFunction
) => {
  switch (by) {
    case ImpactGroup.EntityType:
      return entityUtilClassBase.getFormattedEntityType(value);
    case ImpactGroup.Result:
      return getResultLabels(t)[value as ImpactResult] ?? label;
    default:
      return label;
  }
};

/** How many assets each owner, domain or type has. Choosing one narrows the rows to it. */
const ImpactGroups = ({ group, options, onChange }: ImpactGroupsProps) => {
  const { t } = useTranslation();
  const values = group.values ?? [];
  const label = getGroupOptions(t).find(
    ({ value }) => value === options.groupBy
  )?.label;
  const hidden = values.length - MAX_GROUPS_SHOWN;

  return (
    <Box
      align="center"
      data-testid="impact-groups"
      direction="row"
      gap={2}
      wrap="wrap">
      <Typography size="text-sm" weight="medium">
        {label}
      </Typography>
      {options.group ? (
        <Button
          color="secondary"
          data-testid="impact-clear-group"
          iconTrailing={XClose}
          size="sm"
          onClick={() => onChange({ group: undefined })}>
          {options.group.label}
        </Button>
      ) : null}
      {values.slice(0, MAX_GROUPS_SHOWN).map((count) => (
        <GroupButton
          count={{ ...count, label: getCountLabel(count, options.groupBy, t) }}
          field={group.field}
          key={count.value}
          onChoose={(chosen) => onChange({ group: chosen })}
        />
      ))}
      {hidden > 0 ? (
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('label.plus-count-more', { count: hidden })}
        </Typography>
      ) : null}
      {group.without ? (
        <Typography className="tw:text-tertiary" size="text-sm">
          {`${t('label.none')} ${group.without.toLocaleString()}`}
        </Typography>
      ) : null}
    </Box>
  );
};

export default ImpactGroups;
