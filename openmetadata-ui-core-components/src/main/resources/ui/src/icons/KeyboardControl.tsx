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
    viewBox="0 0 29 20"
    width={size}
    {...props}>
    <path
      d="M12.104 8.605H10.55a1.5 1.5 0 0 0-.174-.536 1.4 1.4 0 0 0-.337-.405 1.5 1.5 0 0 0-.476-.255 1.8 1.8 0 0 0-.58-.089q-.563 0-.983.28-.42.277-.65.81-.23.529-.23 1.286 0 .777.23 1.306.235.53.654.8t.97.27q.308 0 .571-.082.267-.082.472-.238.207-.16.341-.387.139-.228.192-.519l1.555.007q-.06.501-.301.966a2.9 2.9 0 0 1-.643.828 3 3 0 0 1-.96.575q-.552.21-1.253.21-.972 0-1.74-.44A3.13 3.13 0 0 1 6 11.715q-.44-.835-.44-2.02 0-1.19.447-2.024T7.222 6.4a3.4 3.4 0 0 1 1.725-.44q.633 0 1.172.177.544.178.963.519.418.337.681.827.267.49.341 1.122m3.976-.728v1.137h-3.285V7.877zm-2.54-1.306h1.514v5.085q0 .21.063.327a.35.35 0 0 0 .178.16q.117.045.27.046.106 0 .213-.018l.163-.032.238 1.126q-.113.035-.32.081a2.6 2.6 0 0 1-.5.06 2.3 2.3 0 0 1-.959-.145 1.34 1.34 0 0 1-.636-.518q-.227-.352-.223-.888zm3.525 6.761V7.877h1.467v.952h.057q.15-.507.5-.767.353-.263.81-.263a2.3 2.3 0 0 1 .476.054v1.342a2.7 2.7 0 0 0-.64-.082 1.2 1.2 0 0 0-.596.146 1.07 1.07 0 0 0-.56.987v3.086zm5.605-7.273v7.273h-1.513V6.059z"
      fill="currentColor"
    />
  </svg>
);
KeyboardControl.displayName = 'KeyboardControl';
