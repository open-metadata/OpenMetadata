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

export const OpenSearch: FC<Props> = ({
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
      d="M17.435 7.875a.566.566 0 0 0-.566.566 8.43 8.43 0 0 1-8.428 8.428.566.566 0 0 0 0 1.131A9.56 9.56 0 0 0 18 8.44a.566.566 0 0 0-.566-.565"
      fill="#00A3E0"
    />
    <path
      d="M14.02 11.5c.545-.887 1.07-2.07.967-3.727-.214-3.431-3.322-6.034-6.257-5.752-1.149.11-2.328 1.047-2.223 2.724.045.73.402 1.16.982 1.49.551.315 1.26.514 2.064.74.971.273 2.097.58 2.963 1.218 1.037.765 1.746 1.65 1.505 3.307"
      fill="#B9D9EB"
    />
    <path
      d="M2.98 5.5c-.544.887-1.07 2.07-.967 3.727.215 3.431 3.322 6.034 6.257 5.752 1.149-.11 2.329-1.047 2.224-2.724-.046-.729-.403-1.16-.982-1.49-.552-.315-1.261-.514-2.065-.74-.97-.273-2.097-.58-2.963-1.218C3.447 8.043 2.738 7.157 2.98 5.5"
      fill="#00A3E0"
    />
  </svg>
);
OpenSearch.displayName = 'OpenSearch';
