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

export const CalloutInfo: FC<Props> = ({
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
      height={16}
      id="callout-info_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={12}
      x={4}
      y={2}>
      <path d="M15.364 2H4.634v16h10.73z" fill="#fff" />
    </mask>
    <g mask="url(#callout-info_a)">
      <path
        d="M15.365 7.365A5.37 5.37 0 0 0 9.988 2C7.132 2 4.753 4.297 4.635 7.153a5.35 5.35 0 0 0 2.256 4.587c.43.306.677.807.677 1.331v.436c0 .377.306.683.683.683h3.498a.684.684 0 0 0 .683-.683v-.436c0-.542.271-1.042.713-1.36a5.35 5.35 0 0 0 2.226-4.346z"
        fill="#FFD983"
      />
      <path
        d="M8.299 14.191h3.404v.825a.407.407 0 0 1-.407.406h-2.59a.407.407 0 0 1-.407-.406z"
        fill="#DCE2E2"
      />
      <path d="M11.273 15.414h-2.55v.312h2.55z" fill="#C8CECE" />
      <path
        d="M11.444 16.24H8.552a.25.25 0 0 1-.253-.252c0-.142.112-.254.253-.254h2.892c.14 0 .253.112.253.254a.25.25 0 0 1-.253.253"
        fill="#DCE2E2"
      />
      <path d="M11.273 16.238h-2.55v.312h2.55z" fill="#C8CECE" />
      <path
        d="M10 18h.071c.271 0 .536-.087.748-.258l.884-.683H8.299l.883.683c.212.165.477.259.748.259z"
        fill="#6E7777"
      />
      <path
        d="M11.703 17.06v-.354a.16.16 0 0 0-.16-.16H8.459a.16.16 0 0 0-.16.16v.353z"
        fill="#DCE2E2"
      />
      <path
        d="M10.542 11.13s-.041 0-.059-.018a.117.117 0 0 1-.04-.165l1.736-2.998a.5.5 0 0 1-.37.165c-.295 0-.436-.23-.554-.418s-.2-.306-.348-.306-.23.118-.347.306c-.118.189-.26.418-.554.418s-.435-.23-.553-.418-.2-.306-.348-.306-.23.118-.347.306c-.118.189-.26.418-.554.418a.5.5 0 0 1-.37-.165l1.737 2.998a.12.12 0 0 1-.042.165.123.123 0 0 1-.165-.042l-2.16-3.739a.12.12 0 0 1 0-.124.12.12 0 0 1 .105-.059c.295 0 .436.23.554.419s.2.306.347.306.23-.118.348-.306c.117-.189.259-.419.553-.419s.436.23.554.419.2.306.347.306.23-.118.348-.306c.117-.189.259-.419.553-.419s.436.23.554.419c.117.188.2.306.347.306s.23-.118.348-.306c.117-.189.259-.419.553-.419a.13.13 0 0 1 .106.06.12.12 0 0 1 0 .123l-2.161 3.74a.12.12 0 0 1-.106.058z"
        fill="#FFA100"
      />
      <path
        d="M10.4 10.552v-1.09a.39.39 0 0 0-.388-.388h-.024a.39.39 0 0 0-.388.389v1.09c-.224 0-.4.176-.4.4v3.239h1.6v-3.24c0-.223-.177-.4-.4-.4m.655-6.362a1.066 1.066 0 1 0 2.13.001 1.066 1.066 0 0 0-2.13 0"
        fill="#FFEDCA"
      />
    </g>
  </svg>
);
CalloutInfo.displayName = 'CalloutInfo';
