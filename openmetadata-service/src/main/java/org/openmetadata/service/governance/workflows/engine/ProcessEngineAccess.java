package org.openmetadata.service.governance.workflows.engine;

import org.flowable.engine.ProcessEngine;

/**
 * The engine serving right now. WorkflowHandler replaces its engine when workflow settings are
 * saved, so collaborators ask for it on every use instead of holding on to one.
 */
@FunctionalInterface
public interface ProcessEngineAccess {
  ProcessEngine current();
}
