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

export const Github: FC<Props> = ({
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
    <g clipPath="url(#github_a)">
      <mask
        height={16}
        id="github_b"
        mask-type="luminance"
        maskUnits="userSpaceOnUse"
        width={16}
        x={2}
        y={2}>
        <path d="M18 2.164H2v15.673h16z" fill="#fff" />
      </mask>
      <g mask="url(#github_b)">
        <path
          d="M8.766 13.492c-2.063-.25-3.516-1.734-3.516-3.656 0-.781.281-1.625.75-2.188-.203-.515-.172-1.609.063-2.062.624-.078 1.468.25 1.968.703.594-.187 1.219-.281 1.985-.281.765 0 1.39.094 1.953.265.484-.437 1.344-.765 1.969-.687.218.422.25 1.516.046 2.047.5.594.766 1.39.766 2.203 0 1.922-1.453 3.375-3.547 3.64.531.344.89 1.094.89 1.954v1.625c0 .468.391.734.86.547C15.781 16.523 18 13.695 18 10.195c0-4.422-3.594-8.03-8.016-8.03C5.563 2.164 2 5.772 2 10.194a7.88 7.88 0 0 0 5.172 7.422c.422.156.828-.125.828-.547v-1.25a2 2 0 0 1-.75.157c-1.031 0-1.64-.563-2.078-1.61-.172-.422-.36-.672-.719-.719-.187-.015-.25-.093-.25-.187 0-.188.313-.328.625-.328.453 0 .844.281 1.25.86.313.452.64.655 1.031.655s.641-.14 1-.5c.266-.265.47-.5.657-.656"
          fill="#55544F"
        />
      </g>
    </g>
    <defs>
      <clipPath id="github_a">
        <path d="M2 2.164h16v15.674H2z" fill="#fff" />
      </clipPath>
    </defs>
  </svg>
);
Github.displayName = 'Github';
