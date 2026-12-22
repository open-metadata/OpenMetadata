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

export const KeyboardEsc: FC<Props> = ({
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
    viewBox="0 0 26.68 20"
    width={size}
    {...props}>
    <path
      d="M6.7 14.5q-.99 0-1.7-.42-.71-.41-1.09-1.17-.39-.75-.39-1.78 0-1.01.38-1.77.38-.77 1.07-1.2.7-.43 1.63-.43.6 0 1.14.2.55.19.96.59.42.41.66 1.03.24.63.24 1.49v.48H5.03q.03.54.21.92.22.43.6.65.38.21.88.21.33 0 .61-.09.27-.1.47-.29t.3-.46l1.4.28q-.16.53-.54.93-.38.39-.95.61t-1.31.22m-1.66-4.02h3.08q-.04-.36-.16-.67-.17-.41-.51-.65-.34-.23-.84-.23t-.86.24q-.35.23-.53.62-.15.32-.18.69m8.34 4.02q-.75 0-1.33-.22-.58-.21-.96-.63-.37-.42-.48-1.01l1.43-.27q.13.49.47.73.35.23.9.23.56 0 .9-.22.33-.23.33-.56 0-.28-.22-.47-.22-.18-.67-.28l-1.12-.24q-.92-.2-1.38-.66-.46-.45-.46-1.18 0-.6.34-1.05.33-.45.93-.69.59-.25 1.38-.25.74 0 1.28.21.53.21.86.59t.46.89l-1.36.27q-.11-.35-.4-.58-.29-.24-.83-.24-.48 0-.81.21-.32.22-.32.55 0 .29.21.48.22.18.72.29l1.11.23q.93.2 1.38.64.46.44.46 1.13 0 .62-.36 1.1-.36.47-1 .73-.63.27-1.46.27m6.96 0q-.96 0-1.66-.42-.7-.43-1.09-1.19-.38-.76-.38-1.77t.38-1.78q.39-.76 1.09-1.19.7-.42 1.66-.42.54 0 1.01.14t.84.41.62.65.35.86l-1.42.3q-.07-.25-.19-.46t-.29-.36q-.18-.14-.41-.22t-.5-.08q-.53 0-.89.28-.35.29-.52.77-.18.48-.18 1.1 0 .6.18 1.09.17.49.52.77.36.28.89.28.28 0 .51-.08t.41-.23q.18-.16.3-.37.13-.22.19-.48l1.42.3q-.11.49-.35.88-.25.38-.63.65-.37.28-.84.42-.47.15-1.02.15"
      fill="currentColor"
    />
  </svg>
);
KeyboardEsc.displayName = 'KeyboardEsc';
