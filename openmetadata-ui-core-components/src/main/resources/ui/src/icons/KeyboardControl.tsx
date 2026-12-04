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
    viewBox="0 0.2 20 20"
    width={size}
    {...props}>
    <path
      d="M4.18 14.632q-.95 0-1.636-.43a2.85 2.85 0 0 1-1.049-1.198q-.366-.762-.366-1.747 0-.997.375-1.76.375-.766 1.057-1.197.682-.43 1.606-.43.745 0 1.33.276.584.273.942.767.362.495.43 1.155h-1.24a1.5 1.5 0 0 0-.469-.792q-.362-.333-.971-.333-.534 0-.934.281-.396.278-.618.793-.22.511-.221 1.21 0 .716.217 1.236.218.52.614.806.4.285.942.285.362 0 .656-.132.299-.136.498-.388.205-.252.286-.605h1.24a2.4 2.4 0 0 1-.413 1.133q-.345.499-.925.785-.576.285-1.351.285m7.107-6.677v1.022H7.712V7.955zM8.67 6.386h1.275v6.192q0 .37.11.558a.58.58 0 0 0 .286.252q.179.064.388.064.154 0 .268-.022l.18-.034.23 1.053a2.5 2.5 0 0 1-.827.136 2.2 2.2 0 0 1-.938-.179 1.6 1.6 0 0 1-.703-.58q-.27-.39-.269-.984zm4.026 8.114V7.955h1.232v1.04h.068q.18-.53.63-.832a1.8 1.8 0 0 1 1.032-.306 5 5 0 0 1 .541.03v1.218a2 2 0 0 0-.273-.047q-.195-.03-.392-.03-.451 0-.805.192a1.42 1.42 0 0 0-.758 1.283V14.5zm5.88-8.727V14.5h-1.274V5.773z"
      fill="currentColor"
    />
  </svg>
);
KeyboardControl.displayName = 'KeyboardControl';
