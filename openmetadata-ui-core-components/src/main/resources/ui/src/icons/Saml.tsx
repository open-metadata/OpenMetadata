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

export const Saml: FC<Props> = ({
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
      d="M12.195 4.874a.851.851 0 1 0 0-1.702.851.851 0 0 0 0 1.702"
      fill="#44C4A1"
    />
    <path
      d="M9.274 2.194a1.45 1.45 0 0 1 1.451 0l5.672 3.275c.449.259.725.738.725 1.257v6.548c0 .519-.276.998-.725 1.257l-5.672 3.275a1.45 1.45 0 0 1-1.451 0L3.603 14.53a1.45 1.45 0 0 1-.726-1.257V6.726c0-.519.277-.998.726-1.257z"
      fill="#378BF7"
    />
    <path
      d="M12.187 9.616v-.901a2.19 2.19 0 0 0-2.188-2.188 2.19 2.19 0 0 0-2.188 2.188v.9a.644.644 0 0 0-.643.644v2.574c0 .355.289.643.643.643h4.376a.644.644 0 0 0 .643-.643v-2.574a.644.644 0 0 0-.643-.643m-1.747 2.96h-.882l.148-.964A.586.586 0 0 1 10 10.517a.588.588 0 0 1 .293 1.095zm.846-2.96H8.712v-.901a1.288 1.288 0 0 1 2.574 0z"
      fill="#fff"
    />
  </svg>
);
Saml.displayName = 'Saml';
