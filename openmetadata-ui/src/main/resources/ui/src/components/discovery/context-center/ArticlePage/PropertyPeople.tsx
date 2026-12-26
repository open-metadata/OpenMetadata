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

import { Tooltip } from '@openmetadata/ui-core-components';
import { FC } from 'react';
import { EntityReference } from '../../../../generated/entity/type';
import { getRandomColor } from '../../../../utils/ColorUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { ARTICLE_PROPERTY } from './ArticlePage.styles';
import { getInitials } from './ArticlePage.utils';
import { splitPeople } from './articleProperties.utils';

/** The people and teams of a property: by name when there is one, and as initials when there are more. */
const PropertyPeople: FC<{ people?: EntityReference[] }> = ({
  people = [],
}) => {
  const { shown, rest } = splitPeople(
    people.map((person) => ({ id: person.id, name: getEntityName(person) }))
  );
  const restNames = rest.map(({ name }) => name).join(', ');

  return (
    <>
      <span className={ARTICLE_PROPERTY.people}>
        {shown.map(({ id, name }) => (
          <Tooltip excludeTriggerFromTabOrder key={id} title={name}>
            <span
              className={ARTICLE_PROPERTY.person}
              style={{ backgroundColor: getRandomColor(name).color }} // style-guard-allow: everyone has a colour of their own
            >
              <span aria-hidden="true">{getInitials(name)}</span>
              {people.length > 1 && <span className="tw:sr-only">{name}</span>}
            </span>
          </Tooltip>
        ))}
        {rest.length > 0 && (
          <Tooltip excludeTriggerFromTabOrder title={restNames}>
            <span className={ARTICLE_PROPERTY.morePeople}>
              <span aria-hidden="true">{`+${rest.length}`}</span>
              <span className="tw:sr-only">{restNames}</span>
            </span>
          </Tooltip>
        )}
      </span>
      {people.length === 1 && <span>{shown[0].name}</span>}
    </>
  );
};

export default PropertyPeople;
