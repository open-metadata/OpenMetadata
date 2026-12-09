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

export const KeyboardAlt: FC<Props> = ({
  size = 20,
  color = 'currentColor',
  ...props
}) => (
  <svg
    aria-hidden="true"
    color={color}
    fill="none"
    height={size}
    strokeLinecap="round"
    strokeLinejoin="round"
    viewBox="0 0 29 20"
    width={size}
    {...props}>
    <path
      d="M9.006 13.332H7.36l2.51-7.273h1.982l2.507 7.273H12.71l-1.822-5.61h-.056zm-.103-2.859h3.893v1.2H8.903zm7.815-4.414v7.273h-1.513V6.059zm4.113 1.818v1.137h-3.285V7.877zm-2.54-1.306h1.514v5.085q-.001.21.064.327a.35.35 0 0 0 .177.16q.117.045.27.046a1.3 1.3 0 0 0 .213-.018l.163-.032.238 1.126a4 4 0 0 1-.32.081 2.6 2.6 0 0 1-.5.06 2.3 2.3 0 0 1-.959-.145 1.34 1.34 0 0 1-.636-.518q-.227-.352-.223-.888z"
      fill="currentColor"
    />
  </svg>
);
KeyboardAlt.displayName = 'KeyboardAlt';
