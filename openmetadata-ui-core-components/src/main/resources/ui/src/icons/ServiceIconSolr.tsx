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

export const ServiceIconSolr: FC<Props> = ({
  size = 20,
  color: _color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    height={size}
    viewBox="0 0 48 48"
    width={size}
    {...props}>
    <defs>
      <clipPath clipPathUnits="userSpaceOnUse" id="service-icon-solr_a">
        <path d="M0 102.654h203.005V0H0Z" />
      </clipPath>
    </defs>
    <g
      clipPath="url(#service-icon-solr_a)"
      transform="matrix(1.33333 0 0 -1.33333 0 136.872)">
      <path d="m31.112 96.955-17.723-19.16L35.663 88.07a18 18 0 0 1-4.551 8.885m-13.15 5.699a18 18 0 0 1-6.928-1.381l-2.378-20.04 11.883 21.235a18 18 0 0 1-2.577.186m17.877-15.688L14.734 75.155l19.801 2.35a17.97 17.97 0 0 1 1.304 9.461m-7.781-17.291a18.1 18.1 0 0 1 5.7 6.24L15.196 72.23Zm-6.432 32.605L11.295 79.887 30.46 97.613a18 18 0 0 1-8.834 4.667M19.47 66.654a18 18 0 0 1 5.66 1.417l-10.396 1.233ZM1.524 92.034a18 18 0 0 1-1.52-5.796l2.801-5.005zm7.947 8.497a18.1 18.1 0 0 1-6.354-5.675l2.613-13.16z" />
    </g>
  </svg>
);
ServiceIconSolr.displayName = 'ServiceIconSolr';
