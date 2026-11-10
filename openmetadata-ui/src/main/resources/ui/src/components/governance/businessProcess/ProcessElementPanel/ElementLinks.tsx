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
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, XClose } from '@openmetadata/ui-core-components/icons';
import { castArray, compact, noop } from 'lodash';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityReference } from '../../../../generated/entity/type';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { DataAssetOption } from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import DataAssetSelectList from '../../../DataAssets/DataAssetSelectList/DataAssetSelectList';
import { ElementLinksProps, LinkRowProps } from './ProcessElementPanel.types';
import {
  diffLinks,
  isAssetLinkType,
  toAssetOption,
} from './ProcessElementPanel.utils';

const isProcessType = (type: string) => type === EntityType.BUSINESS_PROCESS;
const isPeopleType = (type: string) =>
  !isAssetLinkType(type) && !isProcessType(type);

export const LinkRow = ({
  canEdit,
  link,
  showElement,
  onChangeLinks,
}: LinkRowProps) => {
  const { t } = useTranslation();
  const { elementId, entity } = link;

  return (
    <Box align="center" justify="between">
      <Link
        className="tw:text-sm tw:text-brand-secondary"
        data-testid={`process-link-${entity.id}`}
        to={getEntityDetailsPath(
          entity.type as EntityType,
          entity.fullyQualifiedName ?? ''
        )}>
        {showElement && `${elementId}: `}
        {getEntityName(entity)}
      </Link>
      {canEdit && (
        <ButtonUtility
          color="tertiary"
          data-testid={`unlink-${entity.id}`}
          icon={XClose}
          size="xs"
          tooltip={t('label.unlink')}
          onClick={() => onChangeLinks({ remove: [link] })}
        />
      )}
    </Box>
  );
};

const LinkButton = ({
  label,
  onPress,
}: {
  label: string;
  onPress: () => void;
}) => {
  const { t } = useTranslation();

  return (
    <Button color="link-color" iconLeading={Plus} size="sm" onPress={onPress}>
      {t('label.link-entity', { entity: label })}
    </Button>
  );
};

/** The links of one element and the pickers its kind allows; the server decides which kinds may link to what. */
const ElementLinks = ({
  canEdit,
  elementId,
  groups,
  links,
  businessProcessFqn,
  onChangeLinks,
}: ElementLinksProps) => {
  const { t } = useTranslation();
  const refsOf = (predicate: (type: string) => boolean): EntityReference[] =>
    links.map(({ entity }) => entity).filter(({ type }) => predicate(type));
  const change = (current: EntityReference[], next: EntityReference[]) =>
    onChangeLinks(diffLinks(elementId, current, next));
  const pickAssets =
    (current: EntityReference[]) =>
    (selected?: DataAssetOption | DataAssetOption[]) =>
      change(
        current,
        compact(castArray(selected)).map(({ reference }) => reference)
      );
  const assets = refsOf(isAssetLinkType);
  const processes = refsOf(isProcessType);
  const people = refsOf(isPeopleType);
  const peopleLabel = compact([
    groups.canLinkUsers && t('label.user'),
    groups.canLinkTeams && t('label.team'),
  ]).join(' / ');

  return (
    <Box direction="col" gap={2}>
      <Typography size="text-sm" weight="semibold">
        {t('label.link-plural')}
      </Typography>
      {links.map((link) => (
        <LinkRow
          canEdit={canEdit}
          key={link.entity.id}
          link={link}
          onChangeLinks={onChangeLinks}
        />
      ))}
      {canEdit && groups.assetIndexes.length > 0 && (
        <DataAssetSelectList
          popoverPlacement="bottom start"
          renderTrigger={({ open }) => (
            <LinkButton label={t('label.asset')} onPress={open} />
          )}
          searchIndex={groups.assetIndexes}
          value={assets.map(toAssetOption)}
          onChange={pickAssets(assets)}
        />
      )}
      {canEdit && groups.canLinkProcesses && (
        <DataAssetSelectList
          filterFqns={[businessProcessFqn]}
          popoverPlacement="bottom start"
          renderTrigger={({ open }) => (
            <LinkButton label={t('label.process')} onPress={open} />
          )}
          searchIndex={SearchIndex.BUSINESS_PROCESS}
          value={processes.map(toAssetOption)}
          onChange={pickAssets(processes)}
        />
      )}
      {canEdit && peopleLabel && (
        <UserTeamSelectableList
          hasPermission
          multiple={{ user: groups.canLinkUsers, team: groups.canLinkTeams }}
          owner={people}
          showTeamsTab={groups.canLinkTeams}
          onUpdate={(selected) => change(people, selected ?? [])}>
          <LinkButton label={peopleLabel} onPress={noop} />
        </UserTeamSelectableList>
      )}
    </Box>
  );
};

export default ElementLinks;
