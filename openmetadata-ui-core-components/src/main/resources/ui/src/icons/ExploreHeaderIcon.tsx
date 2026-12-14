/*
 *  Copyright 2025 Collate.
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
import * as React from 'react';
import type { SVGProps, FC } from 'react';
interface Props extends SVGProps<SVGSVGElement> {
  color?: string;
  size?: number;
}

export const ExploreHeaderIcon: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    fill="none"
    height={size}
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M13.077 2H6.923C4.204 2 2 4.281 2 7.096v5.808C2 15.72 4.204 18 6.923 18h6.154C15.796 18 18 15.719 18 12.904V7.096C18 4.28 15.796 2 13.077 2"
      fill="url(#explore-header-icon_a)"
    />
    <path
      d="M10 15a5 5 0 1 0 0-10 5 5 0 0 0 0 10"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <path
      d="M11.329 8.134c.244-.082.366-.122.447-.093a.25.25 0 0 1 .152.151c.029.081-.012.203-.093.448l-.744 2.231a.6.6 0 0 1-.055.133.3.3 0 0 1-.065.065.5.5 0 0 1-.133.055l-2.231.744c-.245.081-.367.122-.448.093a.25.25 0 0 1-.152-.152c-.029-.08.012-.203.094-.447l.743-2.232c.024-.07.035-.104.055-.133a.3.3 0 0 1 .065-.065c.029-.02.064-.031.133-.055z"
      stroke="#fff"
      strokeLinecap="round"
      strokeLinejoin="round"
    />
    <defs>
      <linearGradient
        gradientUnits="userSpaceOnUse"
        id="explore-header-icon_a"
        x1={2}
        x2={18}
        y1={2}
        y2={2}>
        <stop stopColor="#1570EF" />
        <stop offset={1} stopColor="#2E90FA" />
      </linearGradient>
    </defs>
  </svg>
);
ExploreHeaderIcon.displayName = 'ExploreHeaderIcon';
