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

export const CollateAiQualityAgentApplication: FC<Props> = ({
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
      d="m10.952 2.342 1.302 1.073c.23.19.512.306.808.335l1.68.162a1.5 1.5 0 0 1 1.346 1.346l.162 1.68c.029.296.145.578.335.808l1.073 1.302c.456.553.456 1.35 0 1.904l-1.073 1.302c-.19.23-.306.511-.335.808l-.162 1.68a1.5 1.5 0 0 1-1.346 1.346l-1.68.162a1.5 1.5 0 0 0-.808.335l-1.302 1.073a1.5 1.5 0 0 1-1.904 0l-1.302-1.073a1.5 1.5 0 0 0-.809-.335l-1.679-.162a1.496 1.496 0 0 1-1.346-1.346l-.162-1.68a1.5 1.5 0 0 0-.335-.808l-1.073-1.302a1.496 1.496 0 0 1 0-1.904l1.073-1.302c.19-.23.306-.512.335-.809l.162-1.68a1.496 1.496 0 0 1 1.346-1.345l1.68-.162c.296-.029.578-.145.808-.335l1.302-1.073a1.496 1.496 0 0 1 1.904 0"
      fill="#C9EAF8"
    />
    <path
      d="M14.218 10a4.218 4.218 0 1 1-8.437 0 4.218 4.218 0 0 1 8.437 0"
      fill="#6FB9F7"
    />
    <path
      d="M10 5.781q-.549.002-1.059.134a4.22 4.22 0 0 1 0 8.168q.51.133 1.06.134a4.218 4.218 0 1 0 0-8.436"
      fill="#0950C5"
    />
    <path
      d="M9.018 12.145a.6.6 0 0 1-.42-.174l-1.26-1.26a.594.594 0 1 1 .84-.84l.84.84 2.33-2.33a.594.594 0 0 1 .84.84l-2.75 2.75a.6.6 0 0 1-.42.174"
      fill="#fff"
    />
    <path
      clipRule="evenodd"
      d="M15.153 15.676a1.92 1.92 0 0 1-1.922-1.922c0 1.06-.862 1.922-1.922 1.922 1.06 0 1.922.86 1.922 1.92a1.92 1.92 0 0 1 1.922-1.92"
      fill="#0950C5"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="M17.128 16.667a1.054 1.054 0 0 1-1.053-1.054c0 .58-.474 1.053-1.053 1.053.579 0 1.053.47 1.053 1.054 0-.583.47-1.053 1.053-1.053"
      fill="#016AFB"
      fillRule="evenodd"
    />
    <path
      clipRule="evenodd"
      d="M16.52 13.465a1.28 1.28 0 0 1-1.281-1.281 1.28 1.28 0 0 1-1.282 1.281 1.28 1.28 0 0 1 1.282 1.282 1.28 1.28 0 0 1 1.281-1.282"
      fill="#03A0FF"
      fillRule="evenodd"
    />
  </svg>
);
CollateAiQualityAgentApplication.displayName =
  'CollateAiQualityAgentApplication';
