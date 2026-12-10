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

export const Elasticsearch: FC<Props> = ({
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
      d="M18 10.377a3.15 3.15 0 0 0-2.077-2.965q.08-.426.079-.862a4.52 4.52 0 0 0-4.52-4.519c-1.45 0-2.808.692-3.657 1.881A2.405 2.405 0 0 0 3.96 5.819c0 .287.052.575.144.836A3.14 3.14 0 0 0 2 9.62a3.16 3.16 0 0 0 2.09 2.978 4.6 4.6 0 0 0-.079.862 4.515 4.515 0 0 0 4.507 4.506 4.5 4.5 0 0 0 3.657-1.88c.418.326.94.509 1.476.509a2.405 2.405 0 0 0 2.403-2.404 2.5 2.5 0 0 0-.144-.836A3.2 3.2 0 0 0 18 10.377"
      fill="#fff"
    />
    <path
      d="m8.257 8.875 3.565 1.633 3.605-3.161q.08-.395.079-.797a4.025 4.025 0 0 0-4.023-4.023 4 4 0 0 0-3.318 1.75l-.6 3.11z"
      fill="#F4BD19"
    />
    <path
      d="M4.56 12.65a4.047 4.047 0 0 0 3.958 4.846 4.06 4.06 0 0 0 3.344-1.763l.588-3.109-.797-1.515-3.579-1.632z"
      fill="#3CBEB1"
    />
    <path
      d="m4.534 6.47 2.442.575.549-2.782a1.9 1.9 0 0 0-1.176-.392 1.937 1.937 0 0 0-1.815 2.6"
      fill="#E9478C"
    />
    <path
      d="M4.325 7.059c-1.097.352-1.854 1.41-1.854 2.56 0 1.123.692 2.129 1.737 2.52l3.435-3.108-.627-1.345z"
      fill="#2C458F"
    />
    <path
      d="M12.488 15.718c.34.261.745.405 1.163.405a1.937 1.937 0 0 0 1.815-2.6l-2.442-.574z"
      fill="#95C63D"
    />
    <path
      d="m12.984 12.31 2.69.626a2.72 2.72 0 0 0 1.855-2.56 2.7 2.7 0 0 0-1.737-2.52l-3.526 3.082z"
      fill="#176655"
    />
  </svg>
);
Elasticsearch.displayName = 'Elasticsearch';
