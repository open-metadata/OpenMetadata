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
import { isCertificationTag, isTierTag } from './tagCategory.utils';

describe('tagCategory.utils', () => {
  describe('isTierTag', () => {
    it('matches a tag in the Tier classification', () => {
      expect(isTierTag('Tier.Tier1')).toBe(true);
    });

    it('rejects other classifications and a Tier segment deeper in the FQN', () => {
      expect(isTierTag('PII.Sensitive')).toBe(false);
      expect(isTierTag('Custom.Tier.Tier1')).toBe(false);
      expect(isTierTag('TierX.Gold')).toBe(false);
    });
  });

  describe('isCertificationTag', () => {
    it('matches a tag in the Certification classification', () => {
      expect(isCertificationTag('Certification.Gold')).toBe(true);
    });

    it('rejects other classifications and a Certification segment deeper in the FQN', () => {
      expect(isCertificationTag('Tier.Tier1')).toBe(false);
      expect(isCertificationTag('Custom.Certification.Gold')).toBe(false);
    });
  });
});
