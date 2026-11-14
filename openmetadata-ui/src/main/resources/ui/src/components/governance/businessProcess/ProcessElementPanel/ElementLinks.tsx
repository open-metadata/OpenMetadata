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
  ButtonUtility,
  Divider,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ChevronSelectorVertical,
  Lock01,
  Plus,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { castArray, compact, noop } from 'lodash';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import {
  EntityIconSize,
  getEntityIcon,
} from '../../../../utils/EntityIconUtils';
import {
  getEntityName,
  getEntityNameLabel,
} from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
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
    <div className="tw:flex tw:items-center tw:gap-2.5 tw:rounded-lg tw:border tw:border-secondary tw:py-2 tw:pr-2 tw:pl-2.5">
      <span className="tw:flex tw:size-7 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-md tw:bg-utility-brand-50">
        {getEntityIcon(
          entity.type,
          'tw:text-utility-brand-600',
          undefined,
          EntityIconSize.Size16
        )}
      </span>
      <Box className="tw:min-w-0 tw:flex-1" direction="col">
        {link.deleted ? (
          <Typography
            ellipsis
            className="tw:leading-[normal]"
            size="text-sm"
            weight="semibold">
            {name}
          </Typography>
        ) : (
          <Link
            className="tw:truncate tw:text-[13px] tw:leading-[normal] tw:font-semibold tw:text-primary tw:hover:underline"
            data-testid={`process-link-${entity.id}`}
            to={getEntityDetailsPath(
              entity.type as EntityType,
              entity.fullyQualifiedName ?? ''
            )}>
            {name}
          </Link>
        )}
        <Typography
          ellipsis
          className="tw:font-mono tw:text-[11px] tw:leading-[normal]"
          color="secondary">
          {entity.fullyQualifiedName}
        </Typography>
      </Box>
      {link.deleted && (
        <Badge
          color="warning"
          data-testid={`deleted-asset-${entity.id}`}
          size="sm">
          {t('label.deleted-asset')}
        </Badge>
      )}
      <Badge color="gray" size="sm">
        {getEntityNameLabel(entity.type)}
      </Badge>
      {canEdit && (
        <ButtonUtility
          color="tertiary"
          data-testid={`unlink-${entity.id}`}
          icon={XClose}
          size="md"
          tooltip={t('label.unlink')}
          onClick={() => onChangeLinks({ remove: [link] })}
        />
      )}
    </div>
  );
};

const RestrictedRow = () => {
  const { t } = useTranslation();

  return (
    <Box align="center" data-testid="restricted-asset" gap={2}>
      <Lock01 className="tw:size-4 tw:text-fg-quaternary" />
      <Typography
        className="tw:leading-[normal]"
        color="secondary"
        size="text-sm">
        {t('label.restricted-asset')}
      </Typography>
    </Box>
  );
};

const LINK_TRIGGER_CLASS = [
  'tw:flex tw:w-full tw:cursor-pointer tw:items-center tw:gap-2 tw:rounded-lg tw:bg-primary tw:px-3 tw:py-2',
  'tw:text-left tw:text-sm tw:leading-[normal] tw:font-medium tw:text-brand-secondary tw:shadow-xs',
  'tw:outline-1 tw:-outline-offset-1 tw:outline-primary',
  'tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2 tw:focus-visible:outline-brand',
].join(' ');

/** Drawn like the prototype's select, for a picker that opens its own list. */
const LinkTrigger = ({
  label,
  onPress,
}: {
  label: string;
  onPress: () => void;
}) => (
  <button className={LINK_TRIGGER_CLASS} type="button" onClick={onPress}>
    <Plus aria-hidden className="tw:size-4 tw:shrink-0" />
    <span className="tw:flex-1 tw:truncate">{label}</span>
    <ChevronSelectorVertical
      aria-hidden
      className="tw:size-4 tw:shrink-0 tw:text-fg-quaternary"
    />
  </button>
);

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
    <Box className="tw:gap-0.5" direction="col">
      <Typography
        className="tw:leading-[normal]"
        size="text-sm"
        weight="semibold">
        {hasAssets ? t('label.bpmn-data-assets') : t('label.link-plural')}
      </Typography>
      {hasAssets && (
        <Typography
          className="tw:text-[13px] tw:leading-[normal]"
          color="secondary"
          size="text-sm">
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
    <>
      <Divider />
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
              <LinkTrigger
                label={t('label.link-a-data-asset')}
                onPress={open}
              />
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
              <LinkTrigger
                label={t('label.link-entity', { entity: t('label.process') })}
                onPress={open}
              />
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
            <LinkTrigger
              label={t('label.link-entity', { entity: peopleLabel })}
              onPress={noop}
            />
          </UserTeamSelectableList>
        )}
      </Box>
    </>
  );
};

export default ElementLinks;
