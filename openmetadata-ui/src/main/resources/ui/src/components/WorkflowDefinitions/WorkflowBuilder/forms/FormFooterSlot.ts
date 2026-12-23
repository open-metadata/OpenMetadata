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
import { createContext } from 'react';

/**
 * The drawer footer a task-node form's action buttons render into. Each form
 * owns its save state, so the buttons stay in the form and portal out to the
 * drawer's fixed footer; `null` renders them inline below the form.
 */
export const FormFooterSlotContext = createContext<HTMLElement | null>(null);
