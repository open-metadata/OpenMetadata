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
  ConfirmPopover,
  PaginationCardWithControls,
  Skeleton,
  Table,
  TableCard,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Trash01,
  UserPlus01,
  Users01,
} from '@openmetadata/ui-core-components/icons';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { NO_PERMISSION_FOR_ACTION } from '../../../../../../constants/HelperTextUtil';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { User } from '../../../../../../generated/entity/teams/user';
import { EntityReference } from '../../../../../../generated/entity/type';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { getUserEffectiveRoleRefs } from '../../../../../../utils/UserRoleUtils';
import { getUserIdentifier } from '../../../../../../utils/UsersPureUtils';
import CreatePlaceholder from '../../../../../common/EmptyPlaceholder/CreatePlaceholder';
import NoDataPlaceholder from '../../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import SomethingWentWrongPlaceholder from '../../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import SearchBar from '../../../../../common/SearchBarComponent/SearchBar.component';
import { UserTeamSelectableList } from '../../../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import {
  PersonaUserNameCell,
  PersonaUserRefListCell,
} from './PersonaUserCells';
import { PERSONA_MEMBERS_PAGE_SIZE } from './prebuiltPersona.constants';
import { personaMembersQuery } from './prebuiltPersona.queries';
import { getMemberSource } from './prebuiltPersona.utils';

type ColumnId = 'name' | 'email' | 'teams' | 'roles' | 'via' | 'actions';
type Column = { id: ColumnId; label: string; className?: string };

interface PrebuiltPersonaUsersProps {
  persona: Persona;
  canEdit: boolean;
  /** Saves the full list of users and teams; resolves `false` when it failed. */
  onMembersChange: (members: EntityReference[]) => Promise<boolean>;
}

/**
 * The people a prebuilt persona reaches, directly or through a team. Kept apart
 * from `PersonaUsersTab`: that one edits the direct users of custom personas,
 * which this does not change, over other data, columns and removal rules.
 */
const PrebuiltPersonaUsers = ({
  persona,
  canEdit,
  onMembersChange,
}: PrebuiltPersonaUsersProps) => {
  const { t } = useTranslation();
  const [searchText, setSearchText] = useState('');
  const [page, setPage] = useState(1);
  const [isPickerOpen, setIsPickerOpen] = useState(false);

  const { users = [], teams = [] } = persona;
  const members = [...users, ...teams];

  const { data: allMembers } = useQuery(personaMembersQuery(persona, '', 1));
  const { data, isLoading, isError, refetch } = useQuery({
    ...personaMembersQuery(persona, searchText, page),
    placeholderData: keepPreviousData,
  });

  const columns = useMemo<Column[]>(
    () => [
      { id: 'name', label: t('label.name') },
      { id: 'email', label: t('label.email') },
      { id: 'teams', label: t('label.team-plural') },
      { id: 'roles', label: t('label.role-plural') },
      { id: 'via', label: t('label.added-via') },
      { id: 'actions', label: t('label.action-plural'), className: 'tw:w-20' },
    ],
    [t]
  );

  const saveMembers = async (next: EntityReference[]) => {
    const isSaved = await onMembersChange(next);
    if (isSaved) {
      setPage(1);
    }

    return isSaved;
  };

  const renderRemove = (user: User) => {
    const { isDirect, teams: sourceTeams } = getMemberSource(
      user,
      users,
      teams
    );
    const name = getEntityName(user);
    // Someone added both ways keeps the persona through the team, so the direct
    // assignment goes first and the team is a separate, confirmed step.
    const removedIds = new Set(
      isDirect ? [user.id] : sourceTeams.map(({ id }) => id)
    );

    return canEdit ? (
      <ConfirmPopover
        confirmText={t('label.remove')}
        data-testid="remove-persona-user-popover"
        description={
          isDirect
            ? t('message.are-you-sure-you-want-to-remove-child-from-parent', {
                child: name,
                parent: getEntityName(persona),
              })
            : t('message.remove-persona-from-team-confirmation', {
                team: sourceTeams.map(getEntityName).join(', '),
                user: name,
              })
        }
        title={t('label.remove-entity', { entity: name })}
        onConfirm={() =>
          saveMembers(members.filter(({ id }) => !removedIds.has(id)))
        }>
        <ButtonUtility
          data-testid={`remove-user-${user.name}`}
          icon={Trash01}
          tooltip={t('label.remove-entity', { entity: name })}
          tooltipPlacement="left"
        />
      </ConfirmPopover>
    ) : (
      <ButtonUtility
        isDisabled
        data-testid={`remove-user-${user.name}`}
        icon={Trash01}
        tooltip={t(NO_PERMISSION_FOR_ACTION)}
        tooltipPlacement="left"
      />
    );
  };

  const renderCell = (user: User, columnId: ColumnId) => {
    switch (columnId) {
      case 'name':
        return <PersonaUserNameCell user={user} />;
      case 'email':
        return (
          <Typography ellipsis size="text-sm">
            {getUserIdentifier(user)}
          </Typography>
        );
      case 'teams':
        return <PersonaUserRefListCell refs={user.teams} />;
      case 'roles':
        return (
          <PersonaUserRefListCell
            refs={getUserEffectiveRoleRefs(user, t('label.admin-superuser'))}
          />
        );
      case 'via': {
        const source = getMemberSource(user, users, teams);

        return (
          <Box data-testid={`added-via-${user.name}`} gap={1} wrap="wrap">
            {source.isDirect && (
              <Badge color="gray" size="sm" type="color">
                {t('label.direct')}
              </Badge>
            )}
            {source.teams.map((team) => (
              <Badge color="gray" key={team.id} size="sm" type="color">
                {t('label.team-with-name', { name: getEntityName(team) })}
              </Badge>
            ))}
          </Box>
        );
      }
      case 'actions':
        return renderRemove(user);
      default:
        return null;
    }
  };

  const renderEmptyState = () => {
    if (isLoading) {
      return (
        <Box className="tw:p-3" direction="col" gap={2}>
          <Skeleton height={28} variant="rounded" />
          <Skeleton height={28} variant="rounded" />
        </Box>
      );
    }

    return (
      <Box className="tw:relative tw:min-h-48">
        {isError && (
          <SomethingWentWrongPlaceholder onReload={() => void refetch()} />
        )}
        {!isError && searchText && <NoSearchResultsPlaceholder />}
        {!isError && !searchText && <NoDataPlaceholder />}
      </Box>
    );
  };

  const renderUnassigned = () => (
    <Box className="tw:relative tw:min-h-72">
      <CreatePlaceholder
        description={t(
          persona.default
            ? 'message.default-persona-reach-hint'
            : 'message.prebuilt-persona-no-users-description'
        )}
        icon={<Users01 />}
        title={t(
          persona.default
            ? 'label.default-persona'
            : 'message.no-one-has-persona'
        )}
        onCreate={canEdit ? () => setIsPickerOpen(true) : undefined}
      />
    </Box>
  );

  const total = data?.total ?? 0;
  // A team can hold the persona before anyone has joined it.
  const isUnassigned = members.length === 0;

  return (
    <Box data-testid="prebuilt-persona-users" direction="col" gap={3}>
      <Box align="center" gap={3}>
        <Typography
          as="h2"
          className="not-prose tw:m-0"
          size="text-md"
          weight="semibold">
          {t('label.user-plural')}
        </Typography>
        <Badge
          color="gray"
          data-testid="persona-member-count"
          size="sm"
          type="color">
          {String(allMembers?.total ?? 0)}
        </Badge>
        <Box className="tw:flex-1" justify="end">
          {!isUnassigned && (
            <div className="tw:w-70">
              <SearchBar
                removeMargin
                placeholder={t('label.search-entity', {
                  entity: t('label.user-plural'),
                })}
                searchValue={searchText}
                typingInterval={300}
                onSearch={(text) => {
                  setSearchText(text);
                  setPage(1);
                }}
              />
            </div>
          )}
        </Box>
        {canEdit && (
          <UserTeamSelectableList
            hasPermission
            label={t('label.user-plural')}
            multiple={{ user: true, team: true }}
            owner={members}
            popoverProps={{ open: isPickerOpen, onOpenChange: setIsPickerOpen }}
            teamsHint={
              <Typography
                as="p"
                className="tw:px-3 tw:pt-2"
                color="secondary"
                size="text-xs">
                {t('message.persona-team-assignment-hint')}
              </Typography>
            }
            onUpdate={async (selected) => {
              if (await saveMembers(selected ?? [])) {
                setIsPickerOpen(false);
              }
            }}>
            <Button
              color="primary"
              data-testid="add-persona-users"
              iconLeading={UserPlus01}
              size="sm">
              {t('label.add-entity', { entity: t('label.user-plural') })}
            </Button>
          </UserTeamSelectableList>
        )}
      </Box>

      {persona.default && !isUnassigned && (
        <Typography as="p" color="secondary" size="text-sm">
          {t('message.default-persona-reach-hint')}
        </Typography>
      )}

      {isUnassigned ? (
        renderUnassigned()
      ) : (
        <TableCard.Root size="compact" variant="muted">
          <Table
            aria-label={t('label.user-plural')}
            data-testid="prebuilt-persona-users-table"
            size="compact">
            <Table.Header columns={columns}>
              {(column) => (
                <Table.Head
                  className={column.className}
                  id={column.id}
                  isRowHeader={column.id === 'name'}
                  key={column.id}
                  label={column.label}
                />
              )}
            </Table.Header>
            <Table.Body
              items={data?.members ?? []}
              renderEmptyState={renderEmptyState}>
              {(user) => (
                <Table.Row columns={columns} id={user.id} key={user.id}>
                  {(column) => (
                    <Table.Cell key={column.id}>
                      {renderCell(user, column.id as ColumnId)}
                    </Table.Cell>
                  )}
                </Table.Row>
              )}
            </Table.Body>
          </Table>
          {total > PERSONA_MEMBERS_PAGE_SIZE && (
            <PaginationCardWithControls
              page={page}
              pageSize={PERSONA_MEMBERS_PAGE_SIZE}
              pageSizeOptions={[PERSONA_MEMBERS_PAGE_SIZE]}
              total={Math.ceil(total / PERSONA_MEMBERS_PAGE_SIZE)}
              onPageChange={setPage}
            />
          )}
        </TableCard.Root>
      )}
    </Box>
  );
};

export default PrebuiltPersonaUsers;
