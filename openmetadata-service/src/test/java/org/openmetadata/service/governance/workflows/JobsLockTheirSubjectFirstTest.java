/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.governance.workflows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.flowable.job.service.JobProcessorContext;
import org.flowable.job.service.JobProcessorContext.Phase;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;

class JobsLockTheirSubjectFirstTest {
  private static final EntityReference TERM =
      new EntityReference().withType("glossaryTerm").withId(UUID.randomUUID());

  private final List<String> calls = new ArrayList<>();
  private final JobsLockTheirSubjectFirst processor =
      new JobsLockTheirSubjectFirst(
          run -> {
            calls.add("subject of " + run);
            return Optional.of(TERM);
          },
          subject -> calls.add("lock " + subject.getId()),
          job -> calls.add("read again " + job.getProcessInstanceId()));

  @Test
  void aJobOfARunAboutAnEntityLocksItThenReadsItsRunAgain() {
    processor.process(context(Phase.BEFORE_EXECUTE, "run-1"));

    assertEquals(List.of("subject of run-1", "lock " + TERM.getId(), "read again run-1"), calls);
  }

  @Test
  void aJobThatMayCallAnotherSystemLocksNothing() {
    JobProcessorContext context = context(Phase.BEFORE_EXECUTE, "run-1");
    when(((JobEntity) context.getJobEntity()).isExclusive()).thenReturn(false);

    processor.process(context);

    assertTrue(calls.isEmpty());
  }

  @Test
  void aJobBeingCreatedLocksNothing() {
    processor.process(context(Phase.BEFORE_CREATE, "run-1"));

    assertTrue(calls.isEmpty());
  }

  @Test
  void aJobOfNoRunLocksNothing() {
    processor.process(context(Phase.BEFORE_EXECUTE, null));

    assertTrue(calls.isEmpty());
  }

  @Test
  void aRunNamesItsEntityByIdWithoutReadingIt() {
    UUID id = UUID.randomUUID();
    Map<String, Object> variables =
        Map.of(
            RunSubjects.LINK, "<#E::glossaryTerm::glossary.term>", RunSubjects.ID, id.toString());

    assertEquals(
        Optional.of(new EntityReference().withType("glossaryTerm").withId(id)),
        RunSubjects.of(variables::get));
  }

  @Test
  void aRunAboutNoSingleEntityNamesNone() {
    assertEquals(Optional.empty(), RunSubjects.of(Map.<String, Object>of()::get));
    assertEquals(
        Optional.empty(), RunSubjects.of(Map.<String, Object>of(RunSubjects.LINK, List.of())::get));
  }

  private static JobProcessorContext context(Phase phase, String processInstanceId) {
    JobEntity job = mock(JobEntity.class);
    when(job.getProcessInstanceId()).thenReturn(processInstanceId);
    when(job.isExclusive()).thenReturn(true);
    JobProcessorContext context = mock(JobProcessorContext.class);
    when(context.getJobEntity()).thenReturn(job);
    when(context.isInPhase(phase)).thenReturn(true);
    return context;
  }
}
