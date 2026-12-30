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
  Button,
  ButtonUtility,
  ConfirmPopover,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import type { TFunction } from 'i18next';
import { NO_DATA_PLACEHOLDER } from '../../../../../../constants/constants';
import { TabSpecificField } from '../../../../../../enums/entity.enum';
import { Team, TeamType } from '../../../../../../generated/entity/teams/team';
import { User } from '../../../../../../generated/entity/teams/user';
import { EntityReference } from '../../../../../../generated/entity/type';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { getUserEffectiveRoleRefs } from '../../../../../../utils/UserRoleUtils';
import { getUserIdentifier } from '../../../../../../utils/UsersPureUtils';
import RichTextEditorPreviewerV1 from '../../../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import type { ColumnsType } from '../../../../../common/Table/Table.interface';
import type { MembersView } from './Members.types';
import type { TeamTab } from './MembersTeamDetail.types';
import { EntityLinksCell, UserNameCell } from './MembersUserColumns';
import { profileHash, ProfileHashTarget } from './profileHash.utils';

const CUSTOM_PROPERTIES = 'custom-properties' as const;

export const TEAM_FIELDS = [
  TabSpecificField.USERS,
  TabSpecificField.DEFAULT_ROLES,
  TabSpecificField.DEFAULT_PERSONA,
  TabSpecificField.POLICIES,
  TabSpecificField.PARENTS,
  TabSpecificField.CHILDREN_COUNT,
  TabSpecificField.USER_COUNT,
  TabSpecificField.DOMAINS,
  TabSpecificField.OWNERS,
  // The subscription widget reads and saves the team's webhook from it.
  TabSpecificField.PROFILE,
  // Without it the first custom-property save diffs against no extension and
  // sends a whole-map `/extension` patch that wipes every other stored value.
  TabSpecificField.EXTENSION,
  // Resolved recursively on read (excludes the team itself); needed to scope the
  // users search to the whole subtree, mirroring the legacy UserTab search.
  TabSpecificField.DESCENDANT_TEAMS,
].join(',');

export const TEAM_USER_FIELDS = [
  TabSpecificField.ROLES,
  TabSpecificField.TEAMS,
  TabSpecificField.PROFILE,
].join(',');

export const TEAM_DRAG_TYPE = 'team-hierarchy-row';

export const isTeamDropTarget = (target: {
  type: string;
  dropPosition?: string;
}): boolean =>
  target.type === 'root' ||
  (target.type === 'item' && target.dropPosition === 'on');

export const getAvailableTabs = (teamType?: TeamType): TeamTab[] => {
  switch (teamType) {
    case TeamType.Organization:
      return ['teams', 'roles', 'policies', CUSTOM_PROPERTIES];
    case TeamType.Group:
      return ['users', 'assets', 'roles', 'policies', CUSTOM_PROPERTIES];
    default:
      return ['teams', 'users', 'roles', 'policies', CUSTOM_PROPERTIES];
  }
};

export const getTabLabel = (
  tab: TeamTab,
  t: (key: string) => string,
  team: Team,
  childTeamsCount: number,
  assetCount: number
): string => {
  switch (tab) {
    // No count: custom properties are fetched by the table itself, so the tab
    // has no number to show at render time (the other tabs read theirs off the
    // already-loaded team).
    case CUSTOM_PROPERTIES:
      return t('label.custom-property-plural');
    case 'teams':
      return `${t('label.team-plural')} (${childTeamsCount})`;
    case 'users':
      return `${t('label.user-plural')} (${team.users?.length ?? 0})`;
    case 'assets':
      return `${t('label.asset-plural')} (${assetCount})`;
    case 'roles':
      return `${t('label.role-plural')} (${team.defaultRoles?.length ?? 0})`;
    default:
      return `${t('label.policy-plural')} (${team.policies?.length ?? 0})`;
  }
};

// The child-team table is a lazy-loaded tree: a row with sub-teams carries an
// empty `children` array (the expand placeholder TableV2 reads), a leaf carries
// none. On expand the row's real children replace that placeholder.
export const withTeamChildrenPlaceholder = (teams: Team[]): Team[] =>
  teams.map((team) => ({
    ...team,
    children:
      team.childrenCount && team.childrenCount > 0
        ? (team.children as EntityReference[] | undefined) ?? []
        : undefined,
  }));

// Walks the loaded tree and grafts a parent's freshly-fetched children in place
// (mutates `teams`; the caller passes a clone). Mirrors the legacy TeamsPage.
export const updateTeamsHierarchy = (
  teams: Team[],
  parentFqn: string,
  children: Team[]
): void => {
  for (const team of teams) {
    if (team.fullyQualifiedName === parentFqn) {
      team.children = children as unknown as EntityReference[];

      return;
    }
    if (team.children && team.children.length > 0) {
      updateTeamsHierarchy(
        team.children as unknown as Team[],
        parentFqn,
        children
      );
    }
  }
};

export const getChildTeamColumns = (
  t: (key: string, options?: Record<string, unknown>) => string,
  onNavigate: (view: MembersView) => void,
  teamAssetCounts: Record<string, number>
): ColumnsType<Team> => [
  {
    title: t('label.team-plural'),
    dataIndex: 'name',
    key: 'name',
    width: '30%',
    ellipsis: true,
    render: (_: unknown, record: Team) => (
      <Button
        className="tw:max-w-full tw:truncate tw:block tw:text-left"
        color="link-color"
        data-testid={`team-link-${record.name}`}
        size="sm"
        tooltip={getEntityName(record)}
        tooltipPlacement="top"
        onPress={() =>
          onNavigate({
            type: 'team-detail',
            fqn: record.fullyQualifiedName ?? record.name,
            name: getEntityName(record),
          })
        }>
        {getEntityName(record)}
      </Button>
    ),
  },
  {
    title: t('label.type'),
    dataIndex: 'teamType',
    key: 'type',
  },
  {
    title: t('label.sub-team-plural'),
    dataIndex: 'childrenCount',
    key: 'subTeams',
    render: (count: number) => count ?? 0,
  },
  {
    title: t('label.user-plural'),
    dataIndex: 'userCount',
    key: 'users',
    render: (count: number) => count ?? 0,
  },
  {
    title: t('label.asset-plural'),
    dataIndex: 'fullyQualifiedName',
    key: 'assets',
    render: (fullyQualifiedName: string, record: Team) => (
      <Typography data-testid={`team-asset-count-${record.name}`}>
        {teamAssetCounts[fullyQualifiedName] ?? 0}
      </Typography>
    ),
  },
  {
    title: t('label.description'),
    dataIndex: 'description',
    key: 'description',
    width: '30%',
    render: (desc: string) =>
      desc ? (
        <RichTextEditorPreviewerV1 markdown={desc} maxLength={120} />
      ) : (
        <Typography className="tw:text-tertiary" size="text-sm">
          {t('label.no-description')}
        </Typography>
      ),
  },
];

export const getUserColumns = (
  t: TFunction,
  canEditAll: boolean,
  goTo: (target: ProfileHashTarget) => void,
  parentName: string,
  onRemoveUser: (record: User) => Promise<boolean>
): ColumnsType<User> => [
  {
    title: t('label.name'),
    dataIndex: 'name',
    key: 'name',
    ellipsis: true,
    render: (_: unknown, record: User) => (
      <UserNameCell goTo={goTo} record={record} />
    ),
  },
  {
    title: t('label.email'),
    dataIndex: 'email',
    key: 'email',
    ellipsis: true,
    render: (_: unknown, record: User) => (
      <Typography className="tw:truncate tw:block tw:max-w-full">
        {getUserIdentifier(record)}
      </Typography>
    ),
  },
  {
    title: t('label.role-plural'),
    dataIndex: 'roles',
    key: 'roles',
    render: (_: unknown, record: User) => (
      <EntityLinksCell
        emptyLabel={t('label.no-entity', { entity: t('label.role') })}
        goTo={goTo}
        items={getUserEffectiveRoleRefs(record, t('label.admin-superuser'))}
        targetFn={profileHash.role}
      />
    ),
  },
  ...(canEditAll
    ? [
        {
          title: t('label.action-plural'),
          dataIndex: 'actions',
          key: 'actions',
          width: 80,
          render: (_: unknown, record: User) => (
            <ConfirmPopover
              confirmText={t('label.remove')}
              data-testid="remove-from-team-popover"
              description={t(
                'message.are-you-sure-you-want-to-remove-child-from-parent',
                { child: getEntityName(record), parent: parentName }
              )}
              title={t('label.remove-entity', {
                entity: getEntityName(record),
              })}
              onConfirm={() => onRemoveUser(record)}>
              <ButtonUtility
                data-testid={`remove-user-${record.name}`}
                icon={Trash01}
                size="lg"
                tooltip={t('label.remove')}
                tooltipPlacement="left"
              />
            </ConfirmPopover>
          ),
        },
      ]
    : []),
];

export const getEntityRefColumns = (
  t: TFunction,
  canEditAll: boolean,
  isSavingInline: boolean,
  goTo: (target: ProfileHashTarget) => void,
  parentName: string,
  onRemove: (ref: EntityReference) => Promise<boolean>,
  nameHashOf: (ref: EntityReference) => ProfileHashTarget
): ColumnsType<EntityReference> => [
  {
    title: t('label.name'),
    dataIndex: 'name',
    key: 'name',
    width: '30%',
    ellipsis: true,
    render: (_: unknown, record: EntityReference) => (
      <Button
        className="tw:max-w-full tw:truncate tw:block tw:text-left"
        color="link-color"
        size="sm"
        tooltip={getEntityName(record)}
        tooltipPlacement="top"
        onPress={() => goTo(nameHashOf(record))}>
        {getEntityName(record)}
      </Button>
    ),
  },
  {
    title: t('label.description'),
    dataIndex: 'description',
    key: 'description',
    render: (_: unknown, record: EntityReference) =>
      record.description || NO_DATA_PLACEHOLDER,
  },
  ...(canEditAll
    ? [
        {
          title: t('label.action-plural'),
          dataIndex: 'actions',
          key: 'actions',
          width: 80,
          render: (_: unknown, record: EntityReference) => (
            <ConfirmPopover
              confirmText={t('label.remove')}
              data-testid="remove-from-team-popover"
              description={t(
                'message.are-you-sure-you-want-to-remove-child-from-parent',
                { child: getEntityName(record), parent: parentName }
              )}
              title={t('label.remove-entity', {
                entity: getEntityName(record),
              })}
              onConfirm={() => onRemove(record)}>
              <ButtonUtility
                data-testid={`remove-${getEntityName(record)}`}
                icon={Trash01}
                isDisabled={isSavingInline}
                size="lg"
                tooltip={t('label.remove')}
                tooltipPlacement="left"
              />
            </ConfirmPopover>
          ),
        },
      ]
    : []),
];
