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

export const KeyboardControl: FC<Props> = ({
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
    viewBox="0 0 20 17"
    width={size}
    {...props}>
    <g clipPath="url(#keyboard-control_a)" fill="currentColor">
      <path d="M19.675 4.121v8.727H18.4V4.121zm-5.88 8.726V6.3h1.232v1.04h.068q.18-.529.63-.831a1.8 1.8 0 0 1 1.032-.307 6 6 0 0 1 .54.03v1.219a2 2 0 0 0-.272-.047 3 3 0 0 0-.392-.03q-.452 0-.805.192a1.43 1.43 0 0 0-.759 1.282v3.998zm-1.411-6.544v1.022H8.809V6.303zM9.767 4.734h1.274v6.192q0 .37.111.558.111.184.286.252.179.064.388.064.153 0 .268-.022l.18-.034.23 1.053a2.5 2.5 0 0 1-.827.136 2.2 2.2 0 0 1-.938-.179 1.6 1.6 0 0 1-.703-.58q-.27-.39-.269-.984zM7.856 6.957h-1.33a2.03 2.03 0 0 0-.796-1.3 2.2 2.2 0 0 0-.678-.34 2.7 2.7 0 0 0-.788-.115q-.754 0-1.351.379-.593.38-.938 1.112-.34.733-.34 1.79 0 1.066.34 1.798.345.733.942 1.108t1.342.375q.414 0 .784-.11.375-.116.678-.337t.511-.541a2 2 0 0 0 .294-.742l1.33.004a3.6 3.6 0 0 1-.413 1.185 3.3 3.3 0 0 1-.78.929 3.5 3.5 0 0 1-1.083.6q-.609.214-1.33.214-1.132 0-2.019-.537-.886-.54-1.398-1.547Q.326 9.877.326 8.483q0-1.398.512-2.4.51-1.005 1.397-1.542.886-.54 2.016-.541.695 0 1.295.2.606.196 1.087.58.482.379.797.929.315.545.426 1.248" />
    </g>
    <defs>
      <clipPath id="keyboard-control_a">
        <rect fill="#fff" height={16.966} rx={6} width={20} />
      </clipPath>
    </defs>
  </svg>
);
KeyboardControl.displayName = 'KeyboardControl';
