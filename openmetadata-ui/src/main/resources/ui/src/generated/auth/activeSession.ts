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
 * A signed-in session of the current user, shown so the user can recognise and revoke it.
 */
export interface ActiveSession {
    /**
     * Browser name read from the User-Agent, e.g. Chrome. Absent when not recognised.
     */
    browser?: string;
    /**
     * When the session signed in.
     */
    createdAt?: number;
    /**
     * True for the session that made this request.
     */
    current?: boolean;
    /**
     * Kind of device the session signed in from.
     */
    deviceType?: DeviceType;
    /**
     * When the session expires.
     */
    expiresAt?: number;
    /**
     * Opaque handle of the session, used to revoke it. Never the session cookie.
     */
    id: string;
    /**
     * When the session was last used. Updated at most every few minutes.
     */
    lastAccessedAt?: number;
    /**
     * Approximate location of the sign-in.
     */
    location?: SessionLocation;
    /**
     * Operating system read from the User-Agent, e.g. macOS. Absent when not recognised.
     */
    os?: string;
    /**
     * Authentication provider the session signed in with.
     */
    provider?: string;
    /**
     * User-Agent of the browser or client that signed in.
     */
    userAgent?: string;
}

/**
 * Kind of device the session signed in from.
 *
 * Kind of device a session signed in from, read from its User-Agent. Laptops and desktops
 * send the same User-Agent, so every non-mobile device is a desktop.
 */
export enum DeviceType {
    Desktop = "Desktop",
    Mobile = "Mobile",
}

/**
 * Approximate location of the sign-in.
 *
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
