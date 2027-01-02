/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 */

package org.openmetadata.service.projection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CaptureStatementsTest {
  @Test
  void aWriteInsideCaptureIsTheWritesOwnAndCaptureResumesAfterIt() throws Exception {
    final List<Boolean> seen = new ArrayList<>();

    CaptureStatements.capture(
        () -> {
          seen.add(CaptureStatements.capturing());
          CaptureStatements.write(
              () -> {
                seen.add(CaptureStatements.capturing());
                return CaptureStatements.capture(() -> seen.add(CaptureStatements.capturing()));
              });
          return seen.add(CaptureStatements.capturing());
        });

    assertEquals(List.of(true, false, true, true), seen);
    assertFalse(CaptureStatements.capturing());
  }

  @Test
  void aFailedCaptureLeavesTheThreadUnmarked() {
    assertThrows(
        IllegalStateException.class,
        () ->
            CaptureStatements.capture(
                () -> {
                  throw new IllegalStateException("write failed");
                }));

    assertFalse(CaptureStatements.capturing());
  }
}
