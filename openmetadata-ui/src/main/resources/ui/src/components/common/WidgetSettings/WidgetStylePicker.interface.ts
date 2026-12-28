/*
 *  Copyright 2026 Collate.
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
import { ReactNode } from 'react';

export interface WidgetStyleOption<T extends string> {
  id: T;
  label: string;
  description: string;
  hint: string;
}

export interface WidgetStylePickerProps<T extends string> {
  options: WidgetStyleOption<T>[];
  value?: T;
  renderIllustration: (style: T, isSelected: boolean) => ReactNode;
  onChange: (style: T) => void;
}
