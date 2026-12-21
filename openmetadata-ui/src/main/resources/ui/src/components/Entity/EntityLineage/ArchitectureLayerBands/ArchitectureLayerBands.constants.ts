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
// A light tint and a dashed border in the layer colour, which each band sets
// in --architecture-layer-color.
export const ARCHITECTURE_LAYER_BAND_CLASS_NAME = [
  'tw:absolute tw:rounded-2xl tw:border tw:border-dashed',
  'tw:border-[color-mix(in_srgb,var(--architecture-layer-color)_40%,transparent)]',
  'tw:bg-[color-mix(in_srgb,var(--architecture-layer-color)_8%,transparent)]',
].join(' ');
