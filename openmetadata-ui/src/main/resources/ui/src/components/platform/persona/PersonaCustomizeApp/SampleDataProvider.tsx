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

import { QueryClientProvider } from '@tanstack/react-query';
import { PropsWithChildren, useState } from 'react';
import { createSampleQueryClient } from './sampleData.utils';

/** Home widgets inside it show sample entities and send no listing requests. */
const SampleDataProvider = ({ children }: PropsWithChildren) => {
  const [client] = useState(createSampleQueryClient);

  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
};

export default SampleDataProvider;
