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

export const LandingPageIllustration: FC<Props> = ({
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
      d="M15.779 5.138c0-.672-.545-1.216-1.216-1.216H3.621C2.726 3.922 2 4.648 2 5.542v6.08c0 .895.726 1.62 1.621 1.62H9.7m-3.647 1.621h5.673M2 16.078h15.4"
      stroke="#1570EF"
      strokeLinecap="round"
      strokeWidth={1.1}
    />
    <path
      d="M12.942 12.025c-.539-1.141-1.215-2.283-.405-4.566 1.216.761 2.223 1.522 2.223 2.664m-1.367-2.09c.266-1.015.765-1.716 1.367-2.244.614.528 1.02.909 1.425 2.05"
      stroke="#1570EF"
      strokeWidth={1.1}
    />
    <path
      d="M14.969 12.029c-.54-1.142-.406-3.425 2.026-4.947.81 1.522.405 3.805-.81 4.947"
      stroke="#1570EF"
      strokeWidth={1.1}
    />
    <path
      d="m13.471 16.08-1.502-3.487a.405.405 0 0 1 .372-.566h5.253c.29 0 .487.298.372.566l-1.502 3.487"
      stroke="#1570EF"
      strokeLinecap="round"
      strokeWidth={1.1}
    />
    <path
      clipRule="evenodd"
      d="m8.957 10.408.535-.32-.478-1.003h1.091l-2.431-2.73v3.797l.766-.828z"
      fill="#175CD3"
      fillRule="evenodd"
    />
  </svg>
);
LandingPageIllustration.displayName = 'LandingPageIllustration';
