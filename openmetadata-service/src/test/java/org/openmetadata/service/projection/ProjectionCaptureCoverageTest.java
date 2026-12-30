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

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.Handler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.MigrationDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.socket.WsRelayDAO;

/**
 * Every write on a DAO the server attaches goes through the capture decorators as the server
 * installs them; none may be left to the strict-capture refusal.
 */
class ProjectionCaptureCoverageTest {
  private static final List<String> ROOTS =
      List.of(
          CollectionDAO.class.getName(),
          MigrationDAO.class.getName(),
          JobDAO.class.getName(),
          WsRelayDAO.class.getName(),
          "org.openmetadata.service.security.credentials.CredentialSourceDAO");

  private final Jdbi jdbi = Jdbi.create("jdbc:unused");
  private final ProjectionJournal journal =
      new ProjectionJournal(jdbi, Clock.systemUTC(), EnumSet.allOf(ProjectionTarget.class));

  @BeforeEach
  void strictCapture() {
    CaptureWritePolicy.configure(true, new SimpleMeterRegistry());
  }

  @AfterEach
  void restore() {
    CaptureWritePolicy.configure(true, new SimpleMeterRegistry());
  }

  @ParameterizedTest
  @EnumSource(ConnectionType.class)
  void everyServerDaoWriteIsCapturedOrExcluded(final ConnectionType dialect) throws Exception {
    final List<CaptureDecorator> decorators = ProjectionCapture.decorators(jdbi, dialect, journal);
    final Handler source =
        (target, arguments, handles) -> {
          throw new AssertionError("decorated handlers are not invoked here");
        };
    final Set<String> unclassified = new TreeSet<>();
    for (final Class<?> dao : reachableDaos()) {
      for (final Method method : dao.getMethods()) {
        if (method.isDefault()
            || Modifier.isStatic(method.getModifiers())
            || method.isSynthetic()) {
          continue;
        }
        Handler handler = source;
        try {
          for (final CaptureDecorator decorator : decorators) {
            handler = decorator.decorateHandler(handler, dao, method);
          }
        } catch (RuntimeException failure) {
          unclassified.add(
              dao.getName() + " " + method.getName() + " fails to decorate: " + failure);
          continue;
        }
        if (handler instanceof CaptureWritePolicy.Unsupported refused) {
          unclassified.add(dao.getName() + " " + refused.key());
        }
      }
    }
    assertEquals(Set.of(), unclassified, String.join("\n", unclassified));
  }

  @Test
  void noCapturedFamilyIsExcludedWhole() throws ClassNotFoundException {
    final Set<String> capturedFamilies = new TreeSet<>();
    for (final String name : CaptureWritePolicy.EXCLUDED_DAOS) {
      final Class<?> dao = Class.forName(name);
      if (UncapturedDaoPolicy.CAPTURED_FAMILIES.stream()
          .anyMatch(family -> family.isAssignableFrom(dao))) {
        capturedFamilies.add(name);
      }
    }
    assertEquals(Set.of(), capturedFamilies);
  }

  private static Set<Class<?>> reachableDaos() throws ClassNotFoundException {
    final Set<Class<?>> seen = new LinkedHashSet<>();
    final Deque<Class<?>> pending = new ArrayDeque<>();
    for (final String root : ROOTS) {
      pending.add(Class.forName(root));
    }
    while (!pending.isEmpty()) {
      final Class<?> dao = pending.pop();
      if (!seen.add(dao)) {
        continue;
      }
      for (final Method method : dao.getMethods()) {
        if (method.isAnnotationPresent(CreateSqlObject.class)) {
          pending.add(method.getReturnType());
        }
      }
    }
    return seen;
  }
}
