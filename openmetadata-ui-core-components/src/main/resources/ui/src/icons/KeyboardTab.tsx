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

export const KeyboardTab: FC<Props> = ({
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
    viewBox="0 0 24.67 20"
    width={size}
    {...props}>
    <path
      d="M6.84 7.81v1.2H5.57v3.51q0 .36.15.52.16.17.5.17.11 0 .28-.03.17-.02.28-.05l.24 1.18q-.25.08-.52.11-.26.03-.5.03-.94 0-1.45-.47-.5-.46-.5-1.33V9.01h-.93v-1.2h.93V6.26h1.52v1.55Zm3.09 6.69q-.62 0-1.12-.23-.5-.22-.78-.66-.29-.44-.29-1.08 0-.56.21-.92.21-.37.56-.58.36-.22.8-.33.45-.11.93-.16.56-.07.92-.11.36-.05.53-.15.16-.11.16-.33v-.03q0-.32-.13-.55-.12-.23-.38-.35-.25-.12-.63-.12t-.66.12-.45.31q-.18.18-.26.4l-1.41-.29q.19-.58.6-.95.4-.38.96-.57t1.22-.19q.46 0 .93.11t.86.37q.4.25.64.69.24.43.24 1.09v4.38h-1.46v-.91h-.06q-.15.28-.4.52-.26.23-.63.38-.38.14-.9.14m.39-1.13q.48 0 .82-.19t.53-.49q.2-.31.2-.67v-.78q-.08.06-.26.11-.18.06-.4.1t-.43.07q-.22.03-.36.04-.34.05-.62.16-.27.1-.43.29-.15.19-.15.5 0 .28.14.47t.39.29.57.1m8.13 1.11q-.56 0-.93-.19-.38-.19-.6-.46t-.34-.5h-.1v1.04h-1.49V5.63h1.53V8.9h.06q.12-.24.34-.51.21-.27.58-.46.38-.2.96-.2.76 0 1.37.39t.97 1.14.36 1.84q0 1.08-.35 1.84-.35.75-.97 1.15-.61.39-1.39.39m-.41-1.25q.51 0 .86-.28.34-.28.52-.76.17-.48.17-1.09t-.17-1.09-.52-.75q-.34-.27-.86-.27-.5 0-.85.26-.34.26-.52.74-.18.47-.18 1.11 0 .63.18 1.11.18.49.52.75.35.27.85.27"
      fill="currentColor"
    />
  </svg>
);
KeyboardTab.displayName = 'KeyboardTab';
