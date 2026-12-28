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

export const ArticleOpenFolder: FC<Props> = ({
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
    viewBox="0 0 20 20"
    width={size}
    {...props}>
    <path
      d="M2.917 15.417v-10c0-.667.583-1.25 1.25-1.25h3.75L9.584 6.25H15c.667 0 1.25.583 1.25 1.25v1.25M2.917 15.417l1.917-5.833c.167-.5.583-.833 1.083-.833h11c.75 0 1.25.667 1 1.417L16.5 14.585c-.167.5-.583.833-1.083.833z"
      stroke="currentColor"
      strokeWidth={1.417}
    />
  </svg>
);
ArticleOpenFolder.displayName = 'ArticleOpenFolder';
