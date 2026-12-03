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
import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { EntityReference } from '../../../generated/type/entityReference';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getTeamsWithFqnPath, getUserPath } from '../../../utils/RouterUtils';
import { getSettingsLink } from '../../../utils/SettingsModalLinkUtils';
import ContextNewTabLink from '../../common/ContextNewTabLink/ContextNewTabLink';

export const getTaskPersonPath = (reference?: EntityReference) => {
  if (!reference || reference.deleted) {
    return undefined;
  }

  const name = reference.name ?? reference.fullyQualifiedName;
  if (reference.type === 'user' && name) {
    return getSettingsLink(getUserPath(name));
  }

  const teamFqn = reference.fullyQualifiedName ?? name;

  return reference.type === 'team' && teamFqn
    ? getSettingsLink(getTeamsWithFqnPath(teamFqn))
    : undefined;
};

const TaskPersonLink = ({
  children,
  openInNewTab = false,
  reference,
}: {
  children?: ReactNode;
  openInNewTab?: boolean;
  reference?: EntityReference;
}) => {
  const label = children ?? getEntityName(reference);
  const to = getTaskPersonPath(reference);
  const PersonLink = openInNewTab ? ContextNewTabLink : Link;

  return to ? (
    <PersonLink className="tw:font-medium tw:text-brand-secondary" to={to}>
      {label}
    </PersonLink>
  ) : (
    <>{label}</>
  );
};

export default TaskPersonLink;
