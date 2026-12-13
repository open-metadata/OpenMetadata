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

export const Slack: FC<Props> = ({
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
      d="M7.867 1.984A1.602 1.602 0 0 0 6.735 4.72a1.6 1.6 0 0 0 1.132.47h1.6V3.588a1.6 1.6 0 0 0-1.6-1.603m0 4.275H3.6c-.884 0-1.6.718-1.6 1.604 0 .885.716 1.603 1.6 1.603h4.267c.883 0 1.6-.718 1.6-1.603 0-.886-.717-1.604-1.6-1.604"
      fill="#36C5F0"
    />
    <path
      d="M18 7.863c0-.886-.716-1.604-1.6-1.604s-1.6.718-1.6 1.604v1.603h1.6A1.6 1.6 0 0 0 18 7.863m-4.267 0V3.588a1.6 1.6 0 0 0-1.6-1.604c-.883 0-1.6.718-1.6 1.604v4.274a1.602 1.602 0 0 0 2.732 1.134c.3-.3.469-.708.468-1.133"
      fill="#2EB67D"
    />
    <path
      d="M12.133 18.017a1.602 1.602 0 0 0 0-3.207h-1.6v1.603c0 .886.716 1.604 1.6 1.604m0-4.275H16.4a1.602 1.602 0 0 0 1.132-2.737c-.3-.3-.707-.47-1.132-.47h-4.267a1.602 1.602 0 0 0-1.132 2.736 1.6 1.6 0 0 0 1.132.47"
      fill="#ECB22E"
    />
    <path
      d="M2 12.138a1.6 1.6 0 0 0 1.6 1.603 1.6 1.6 0 0 0 1.6-1.603v-1.603H3.6c-.884 0-1.6.718-1.6 1.603m4.267 0v4.275a1.602 1.602 0 0 0 2.732 1.134c.3-.301.468-.709.468-1.134v-4.275a1.6 1.6 0 0 0-1.6-1.603c-.884 0-1.6.718-1.6 1.603"
      fill="#E01E5A"
    />
  </svg>
);
Slack.displayName = 'Slack';
