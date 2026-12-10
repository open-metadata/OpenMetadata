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

export const ServiceIconRill: FC<Props> = ({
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
      d="M2 2.92A.92.92 0 0 1 2.92 2h14.16a.92.92 0 0 1 .92.92v14.16a.92.92 0 0 1-.92.92H2.92a.92.92 0 0 1-.92-.92z"
      fill="#3524C7"
    />
    <path
      d="M11.587 6.488h-1.425V7.8h1.424zm2.473 0 .006 7.022h1.43V6.488zm-1.95 7.022h1.43V6.488h-1.434zm-2.946-3.234q.517-.62.517-1.45 0-1.046-.656-1.692t-1.763-.646H4.043l.74 1.456h2.243q.512 0 .785.261a.9.9 0 0 1 .271.682c0 .28-.099.497-.297.671q-.297.261-.81.261h-2.44v3.69h1.323v-2.388l2.07 2.388h2.07l-2.234-2.44q.882-.173 1.4-.793m2.423-1.956h-1.425v5.19h1.424z"
      fill="#fff"
    />
  </svg>
);
ServiceIconRill.displayName = 'ServiceIconRill';
