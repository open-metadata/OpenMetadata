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

export const CollateAiTierAgentApplication: FC<Props> = ({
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
    <mask
      height={14}
      id="collate-ai-tier-agent-application_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={14}
      x={2}
      y={2}>
      <path d="M15.115 2H2v13.115h13.115z" fill="#fff" />
    </mask>
    <g mask="url(#collate-ai-tier-agent-application_a)">
      <path d="M8.558 2h-.1L6.3 6.372h2.257l.256-2.08z" fill="#FF7037" />
      <path
        d="M8.557 6.371H6.299l-2.156 4.372h4.414l.256-2.122z"
        fill="#FFE377"
      />
      <path
        d="M4.143 10.742 2 15.087v.027h6.557l.257-2.318-.257-2.054z"
        fill="#9DE1F7"
      />
      <path d="M12.973 10.742H8.559v4.372h6.557v-.027z" fill="#2FBFEF" />
      <path d="M8.559 10.743h4.414L10.816 6.37H8.559z" fill="#FFB555" />
      <path d="M10.816 6.372 8.659 2h-.1v4.372z" fill="#FF4C04" />
    </g>
    <mask
      height={8}
      id="collate-ai-tier-agent-application_b"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={8}
      x={10}
      y={10}>
      <path d="M18 10.656h-7.344v7.345h7.345z" fill="#fff" />
    </mask>
    <g fill="#000" mask="url(#collate-ai-tier-agent-application_b)">
      <path d="M12.836 14.768a.18.18 0 0 0-.136-.3h-.464a2.1 2.1 0 0 1 2.093-2.237 2.1 2.1 0 0 1 1.437.573l.655-.766a3.08 3.08 0 0 0-2.093-.811 3.08 3.08 0 0 0-2.194.909 3.08 3.08 0 0 0-.906 2.333h-.39a.18.18 0 0 0-.137.3l.882 1.011.185.213.666-.764zm5.121-.59-.658-.755-.41-.47-.584.67-.483.555a.18.18 0 0 0 .136.299h.464a2.1 2.1 0 0 1-2.093 1.95c-.483 0-.929-.164-1.284-.44l-.654.766a3.08 3.08 0 0 0 1.938.68c.83 0 1.608-.323 2.195-.91a3.08 3.08 0 0 0 .905-2.046h.391a.18.18 0 0 0 .137-.3" />
    </g>
  </svg>
);
CollateAiTierAgentApplication.displayName = 'CollateAiTierAgentApplication';
