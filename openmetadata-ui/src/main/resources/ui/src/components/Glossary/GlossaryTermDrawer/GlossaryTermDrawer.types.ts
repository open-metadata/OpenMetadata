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
import { GlossaryTermForm } from '../AddGlossaryTermForm/AddGlossaryTermForm.interface';

export interface GlossaryTermDrawerProps {
  // Whether the user may declare a property on the parent the term is created under.
  canCreateProperty?: boolean;
  editMode: boolean;
  glossaryTermFQN?: string;
  // The glossary a top-level term is created in; unused when a parent term is given.
  glossaryFQN?: string;
  // Rejects to keep the drawer open; the parent unmounts it on success.
  onSave: (value: GlossaryTermForm) => Promise<void>;
  onCancel: () => void;
}
