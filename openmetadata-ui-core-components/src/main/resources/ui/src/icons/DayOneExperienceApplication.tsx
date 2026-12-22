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

export const DayOneExperienceApplication: FC<Props> = ({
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
      id="day-one-experience-application_a"
      mask-type="luminance"
      maskUnits="userSpaceOnUse"
      width={16}
      x={2}
      y={2}>
      <path d="M18 2H2v16h16z" fill="#fff" />
    </mask>
    <g mask="url(#day-one-experience-application_a)">
      <path
        d="M17.757 3.76v12.48c0 .838-.679 1.517-1.517 1.517H3.76a1.517 1.517 0 0 1-1.518-1.517V3.76c0-.837.679-1.518 1.518-1.518h12.48c.838 0 1.517.681 1.517 1.518"
        fill="#E5E5E5"
      />
      <path
        d="M17.03 17.211H2.968a.183.183 0 0 1-.182-.181c0-.1.083-.182.182-.182h14.06c.1 0 .182.082.182.181 0 .1-.082.182-.181.182m.001-1.07H2.968a.183.183 0 0 1-.182-.182c0-.1.083-.182.182-.182h14.06c.1 0 .182.083.182.182 0 .1-.082.182-.181.182m.001-1.071H2.968a.183.183 0 0 1-.182-.181c0-.1.083-.182.182-.182h14.06a.182.182 0 0 1 .001.364m.001-1.075H2.968a.183.183 0 0 1-.182-.181c0-.1.083-.182.182-.182h14.06a.182.182 0 0 1 .001.363"
        fill="#C1C0C5"
      />
      <path
        d="M17.757 5.028V3.76c0-.837-.679-1.518-1.517-1.518H3.76c-.839 0-1.518.681-1.518 1.518v1.268z"
        fill="#6E7FED"
      />
      <path
        d="M3.886 4.194a.48.48 0 1 0 0-.96.48.48 0 0 0 0 .96m1.254 0a.48.48 0 1 0 0-.96.48.48 0 0 0 0 .96m1.256 0a.48.48 0 1 0 0-.96.48.48 0 0 0 0 .96m10.017-.229H10.55a.183.183 0 0 1-.182-.182c0-.099.083-.181.182-.181h5.864c.1 0 .182.082.182.181 0 .1-.082.182-.184.182"
        fill="#fff"
      />
      <path
        d="M6.564 10.886a1.576 1.576 0 1 0 0-3.152 1.576 1.576 0 0 0 0 3.152"
        fill="#C1C0C5"
      />
      <path
        d="M6.566 6.818c.73 0 1.385.315 1.838.814l.815-.741a3.58 3.58 0 0 0-2.653-1.176z"
        fill="#FC8068"
      />
      <path
        d="M10.159 9.306a3.6 3.6 0 0 0-.94-2.42l-.815.743a2.49 2.49 0 0 1-.47 3.76l.606.92a3.59 3.59 0 0 0 1.619-3.003"
        fill="#FCD131"
      />
      <path
        d="M4.072 9.308a2.49 2.49 0 0 1 2.492-2.49V5.715a3.595 3.595 0 0 0-3.595 3.593c0 .766.24 1.473.65 2.058l.904-.63a2.5 2.5 0 0 1-.451-1.428"
        fill="#8C9FFA"
      />
      <path
        d="M6.567 11.801a2.48 2.48 0 0 1-2.044-1.067l-.904.63a3.586 3.586 0 0 0 4.921.949l-.606-.922c-.392.26-.863.41-1.367.41m5.687-3.208v3.675c0 .174-.14.315-.315.315h-.626a.315.315 0 0 1-.315-.315V8.593c0-.175.14-.316.315-.316h.626c.174 0 .315.141.315.316"
        fill="#4EC4A5"
      />
      <path
        d="M17.03 7.75v4.519c0 .175-.14.315-.314.315h-.626a.314.314 0 0 1-.313-.315V7.75c0-.172.141-.312.313-.312h.626c.174 0 .315.14.315.312"
        fill="#FCD131"
      />
      <path
        d="M13.806 9.762v2.507c0 .174-.14.315-.315.315h-.626a.314.314 0 0 1-.312-.315V9.762c0-.172.14-.313.312-.313h.626c.174 0 .315.14.315.313"
        fill="#FC8068"
      />
      <path
        d="M15.492 6.27v5.997a.315.315 0 0 1-.313.316h-.626a.315.315 0 0 1-.315-.316V6.27c0-.175.14-.313.315-.313h.626c.172 0 .313.138.313.313"
        fill="#8C9FFA"
      />
    </g>
  </svg>
);
DayOneExperienceApplication.displayName = 'DayOneExperienceApplication';
