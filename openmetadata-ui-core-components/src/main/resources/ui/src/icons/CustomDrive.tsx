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

export const CustomDrive: FC<Props> = ({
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
      d="M4.827 13.105c-3.381 0-3.818-3.85-.83-6.095-.114-3.475 3.38-5.293 6.198-2.62 2.311-.427 3.664.16 4.565 2.192 4.622 1.23 3.966 6.523.133 6.523"
      stroke="#147BF1"
      strokeLinecap="round"
      strokeWidth={1.3}
    />
    <path
      d="M13.646 14.982v-2.401c0-.713-.578-1.291-1.291-1.291h-1.58c-.396 0-.77-.182-1.014-.492l-.143-.182a1.9 1.9 0 0 0-1.495-.725h-.959a1.29 1.29 0 0 0-1.29 1.29v3.801c0 1.052.851 1.904 1.903 1.904h3.965a1.904 1.904 0 0 0 1.904-1.904"
      fill="#147BF1"
    />
  </svg>
);
CustomDrive.displayName = 'CustomDrive';
