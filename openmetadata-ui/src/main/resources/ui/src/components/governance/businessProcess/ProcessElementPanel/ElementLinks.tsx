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
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Lock01, Plus, XClose } from '@openmetadata/ui-core-components/icons';
import { castArray, compact, noop } from 'lodash';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { EntityIconSize } from '../../../../utils/EntityIconUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
import searchClassBase from '../../../../utils/SearchClassBase';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import { DataAssetOption } from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import DataAssetSelectList from '../../../DataAssets/DataAssetSelectList/DataAssetSelectList';
import { DATA_KINDS } from '../ProcessCanvas/bpmn.types';
import { ElementLinksProps, LinkRowProps } from './ProcessElementPanel.types';
import {
  diffLinks,
  isPeopleLinkType,
  isProcessLinkType,
} from './ProcessElementPanel.utils';

const DATA_ELEMENT_KINDS: ReadonlySet<string> = new Set(DATA_KINDS);

export const LinkRow = ({
  canEdit,
  link,
  showElement,
  onChangeLinks,
}: LinkRowProps) => {
  const { t } = useTranslation();
  const { elementId, entity } = link;
  const name = `${showElement ? `${elementId}: ` : ''}${getEntityName(entity)}`;

  return (
    <Box align="center" gap={2} justify="between">
      <Box align="center" className="tw:min-w-0" gap={2}>
        {searchClassBase.getEntityIconWithBg(
          entity.type,
          EntityIconSize.Size16
        )}
        <Box className="tw:min-w-0" direction="col">
          {link.deleted ? (
            <Typography ellipsis size="text-sm">
              {name}
            </Typography>
          ) : (
            <Link
              className="tw:truncate tw:text-sm tw:text-brand-secondary"
              data-testid={`process-link-${entity.id}`}
              to={getEntityDetailsPath(
                entity.type as EntityType,
                entity.fullyQualifiedName ?? ''
              )}>
              {name}
            </Link>
          )}
          <Typography ellipsis color="secondary" size="text-xs">
            {entity.fullyQualifiedName}
          </Typography>
        </Box>
      </Box>
      <Box align="center" gap={1}>
        {link.deleted && (
          <Badge
            color="warning"
            data-testid={`deleted-asset-${entity.id}`}
            size="sm">
            {t('label.deleted-asset')}
          </Badge>
        )}
        <Badge color="gray" size="sm">
          {entity.type}
        </Badge>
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
    </Box>
  );
};

const RestrictedRow = () => {
  const { t } = useTranslation();

  return (
    <Box align="center" data-testid="restricted-asset" gap={2}>
      <Lock01 className="tw:size-4 tw:text-fg-quaternary" />
      <Typography color="secondary" size="text-sm">
        {t('label.restricted-asset')}
      </Typography>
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

const LinksHeading = ({
  hasAssets,
  kind,
}: {
  hasAssets: boolean;
  kind: string;
}) => {
  const { t } = useTranslation();
  const hint = DATA_ELEMENT_KINDS.has(kind)
    ? 'message.bpmn-data-assets-hint'
    : 'message.bpmn-step-assets-hint';

  return (
    <Box direction="col">
      <Typography size="text-sm" weight="semibold">
        {hasAssets ? t('label.data-asset-plural') : t('label.link-plural')}
      </Typography>
      {hasAssets && (
        <Typography color="secondary" size="text-xs">
          {t(hint)}
        </Typography>
      )}
    </Box>
  );
};

const ElementLinks = ({
  canEdit,
  elementId,
  groups,
  kind,
  links,
  restrictedCount,
  businessProcessFqn,
  onChangeLinks,
}: ElementLinksProps) => {
  const { t } = useTranslation();
  const linkedFqns = compact(
    links.map(({ entity }) => entity.fullyQualifiedName)
  );
  const people = links
    .map(({ entity }) => entity)
    .filter(({ type }) => isPeopleLinkType(type));
  const add = (selected?: DataAssetOption | DataAssetOption[]) => {
    const option = castArray(selected)[0];

    return option
      ? onChangeLinks(diffLinks(elementId, [], [option.reference]))
      : Promise.resolve();
  };
  const peopleLabel = compact([
    groups.canLinkUsers && t('label.user'),
    groups.canLinkTeams && t('label.team'),
  ]).join(' / ');

  return (
    <Box data-testid="process-element-links" direction="col" gap={2}>
      <LinksHeading hasAssets={groups.assetIndexes.length > 0} kind={kind} />
      {links.map((link) => (
        <LinkRow
          canEdit={canEdit}
          key={link.entity.id}
          link={link}
          onChangeLinks={onChangeLinks}
        />
      ))}
      {Array.from({ length: restrictedCount }, (_, index) => (
        <RestrictedRow key={index} />
      ))}
      {canEdit && groups.assetIndexes.length > 0 && (
        <DataAssetSelectList
          filterFqns={linkedFqns}
          popoverPlacement="bottom start"
          renderTrigger={({ open }) => (
            <LinkButton label={t('label.asset')} onPress={open} />
          )}
          searchIndex={groups.assetIndexes}
          selectionMode="single"
          onChange={add}
        />
      )}
      {canEdit && groups.canLinkProcesses && (
        <DataAssetSelectList
          filterFqns={[
            businessProcessFqn,
            ...links
              .filter(({ entity }) => isProcessLinkType(entity.type))
              .flatMap(({ entity }) => compact([entity.fullyQualifiedName])),
          ]}
          popoverPlacement="bottom start"
          renderTrigger={({ open }) => (
            <LinkButton label={t('label.process')} onPress={open} />
          )}
          searchIndex={SearchIndex.BUSINESS_PROCESS}
          selectionMode="single"
          onChange={add}
        />
      )}
      {canEdit && peopleLabel && (
        <UserTeamSelectableList
          hasPermission
          multiple={{ user: groups.canLinkUsers, team: groups.canLinkTeams }}
          owner={people}
          showTeamsTab={groups.canLinkTeams}
          onUpdate={(selected) =>
            onChangeLinks(diffLinks(elementId, people, selected ?? []))
          }>
          <LinkButton label={peopleLabel} onPress={noop} />
        </UserTeamSelectableList>
      )}
    </Box>
  );
};

export default ElementLinks;
