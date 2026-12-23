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

// Main entry point for OpenMetadata UI Core Components
// Re-export everything from organized modules

// Color system
export * from './colors';

// Components
export * from './components';

// Utilities
export * from './utils';

// Hooks
export { useBreakpoint } from './hooks/use-breakpoint';
export { useOverflowEdges } from './hooks/use-overflow-edges';

// Types (kept at root for convenience)
export * from './types';

// DatePicker values must come from the same date-package instance as its types.
export { parseDate } from '@internationalized/date';

// Chart tooltips, without loading echarts (the charts live in `/charts`)
export { hideChartTooltips } from './charts/tooltip-events';

// i18n
export * from './locale';
export * from './i18n/useCoreTranslation';
