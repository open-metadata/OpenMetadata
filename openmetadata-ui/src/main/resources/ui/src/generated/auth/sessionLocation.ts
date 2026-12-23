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
/**
 * Approximate location of a sign-in, taken from the geo headers a proxy or CDN adds. The
 * client IP is never stored.
 */
export interface SessionLocation {
    /**
     * City of the sign-in.
     */
    city?: string;
    /**
     * Country of the sign-in, usually an ISO 3166-1 alpha-2 code.
     */
    country?: string;
    /**
     * Region or state of the sign-in.
     */
    region?: string;
}
