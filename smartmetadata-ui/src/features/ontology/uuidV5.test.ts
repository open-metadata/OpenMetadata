/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import { uuidV5 } from './uuidV5';

describe('uuidV5', () => {
  it('matches RFC 4122 UUID v5 for the official URL namespace', () => {
    expect(uuidV5('class-abc:concept-operation')).toBe('0887cfad-ce39-596d-9d2f-311f1f941d90');
    expect(uuidV5('class-abc:concept')).toBe('5c80beb4-bada-5838-9eff-4973e373a98f');
  });
});
