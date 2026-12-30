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
 * Whether the user has dismissed the "Classic to AI mode" intro video that opens on their
 * first AI-mode visit. Stored on the server so the video does not reopen on another browser
 * or device.
 */
export interface AIModeIntroVideoPreference {
    config: Config;
    type:   Type;
}

export interface Config {
    /**
     * True once the user has closed the intro video.
     */
    seen: boolean;
}

export enum Type {
    AIModeIntroVideo = "aiModeIntroVideo",
}
