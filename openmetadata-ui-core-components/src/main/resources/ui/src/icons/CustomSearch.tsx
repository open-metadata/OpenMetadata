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

export const CustomSearch: FC<Props> = ({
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
      d="m14.085 12.563-1.188-1.194a.27.27 0 0 0-.212-.08.27.27 0 0 0-.198.11 4.9 4.9 0 0 1-1.091 1.079.27.27 0 0 0-.034.41l1.199 1.199a.27.27 0 0 0 .382 0l1.142-1.142a.27.27 0 0 0 0-.382"
      fill="#35198E"
    />
    <path
      d="M8.215 14.43a6.215 6.215 0 1 0 0-12.43 6.215 6.215 0 0 0 0 12.43"
      fill="#0968DA"
    />
    <path
      d="M8.214 13.35a5.134 5.134 0 1 0 0-10.268 5.134 5.134 0 0 0 0 10.269"
      fill="#EEE"
    />
    <path
      d="M17.524 15.232 15.04 12.75l-2.29 2.29 2.482 2.485a1.6 1.6 0 0 0 1.146.475h.001a1.621 1.621 0 0 0 1.145-2.768"
      fill="#0968DA"
    />
    <path
      d="M14.848 12.56a.81.81 0 0 0-1.146.001l-1.143 1.143a.81.81 0 0 0 0 1.146l.573.574 2.29-2.29z"
      fill="#35198E"
    />
    <path
      d="M11.458 7.406h-.383a3 3 0 0 0-.265-.638l.27-.27a.54.54 0 0 0 .001-.765l-.382-.382a.54.54 0 0 0-.764 0l-.272.27a3 3 0 0 0-.638-.265v-.382a.54.54 0 0 0-.54-.54h-.54a.54.54 0 0 0-.54.54v.382a3 3 0 0 0-.639.266l-.27-.271a.553.553 0 0 0-.765 0l-.382.382a.543.543 0 0 0 0 .764l.27.271a3 3 0 0 0-.265.638h-.382a.54.54 0 0 0-.54.54v.541a.54.54 0 0 0 .54.54h.382q.096.335.266.638l-.271.271a.543.543 0 0 0 0 .765l.382.382a.553.553 0 0 0 .764 0l.271-.271q.304.17.638.265v.383a.54.54 0 0 0 .54.54h.541a.54.54 0 0 0 .54-.54v-.383q.335-.095.638-.265l.271.27a.54.54 0 0 0 .765 0l.382-.381a.543.543 0 0 0 0-.764l-.271-.272q.17-.303.265-.638h.383a.54.54 0 0 0 .54-.54v-.54a.54.54 0 0 0-.54-.54"
      fill="#78909C"
    />
    <path
      d="M8.215 9.836a1.621 1.621 0 1 0 0-3.242 1.621 1.621 0 0 0 0 3.242"
      fill="#EEE"
    />
  </svg>
);
CustomSearch.displayName = 'CustomSearch';
