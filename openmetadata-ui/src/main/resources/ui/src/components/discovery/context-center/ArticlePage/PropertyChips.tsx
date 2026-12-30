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

import { FC, SVGProps } from 'react';
import { ARTICLE_PROPERTY } from './ArticlePage.styles';

interface PropertyChipsProps {
  /** Two values can have the same name, so each has a key of its own. */
  values: { key: string; name: string }[];
  Icon?: FC<SVGProps<SVGSVGElement> & { size?: number }>;
}

/** The values of a property, one chip each. */
const PropertyChips: FC<PropertyChipsProps> = ({ values, Icon }) => (
  <>
    {values.map(({ key, name }) => (
      <span className={ARTICLE_PROPERTY.chip} key={key}>
        {Icon && <Icon className="tw:flex-none" size={13} />}
        {name}
      </span>
    ))}
  </>
);

export default PropertyChips;
