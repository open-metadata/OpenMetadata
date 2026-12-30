package org.openmetadata.it.tests.ontology;

import java.net.URI;
import java.util.UUID;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TaskResolution;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.TaskRepository;
import org.openmetadata.service.ontology.OntologyReview;

/**
 * An open review task about an in-review release of an ontology, stored as the task repository
 * stores one: {@code about} lives in a relationship row, not in the task JSON. Every row is the
 * fixture's own, under the ontology name it is given.
 */
public record OntologyReviewFixture(TaskRepository tasks, Task task, UUID ontologyId) {
  public static OntologyReviewFixture create(
      TaskRepository tasks, String ontologyName, UUID workflowDefinitionId) {
    UUID taskId = UUID.randomUUID();
    String name = "Review" + taskId;
    Ontology root =
        new Ontology()
            .withId(UUID.randomUUID())
            .withName(ontologyName)
            .withFullyQualifiedName(ontologyName)
            .withIri(URI.create("https://example.org/" + ontologyName))
            .withNamespace(URI.create("https://example.org/" + ontologyName + "/"))
            .withUpdatedAt(1L)
            .withUpdatedBy("admin");
    Entity.getCollectionDAO().ontologyEntityDAO().insert(root, root.getFullyQualifiedName());
    OntologyRelease definition =
        new OntologyRelease()
            .withId(UUID.randomUUID())
            .withName(name)
            .withFullyQualifiedName(name)
            .withOntology(root.getEntityReference())
            .withReleaseRevision(1L)
            .withSourceWorkingRevision(0L)
            .withVersion(0.1)
            .withUpdatedBy("admin")
            .withUpdatedAt(1L)
            .withEntityStatus(EntityStatus.IN_REVIEW)
            .withReviewAuthor("admin")
            .withReviewTask(taskId);
    Entity.getCollectionDAO().ontologyReleaseDAO().insert(definition, name);
    Task task =
        new Task()
            .withId(taskId)
            .withName(name)
            .withTaskId("TASK-" + taskId.toString().substring(0, 8))
            .withCategory(TaskCategory.Approval)
            .withType(TaskEntityType.RequestApproval)
            .withStatus(TaskEntityStatus.Open)
            .withAbout(definition.getEntityReference())
            .withOntologyReview(OntologyReview.target(definition))
            .withWorkflowDefinitionId(workflowDefinitionId)
            .withVersion(0.1)
            .withCreatedAt(1L)
            .withUpdatedAt(1L)
            .withUpdatedBy("admin");
    tasks.setFullyQualifiedName(task);
    Entity.getCollectionDAO()
        .taskDAO()
        .insertTask(
            task.getId().toString(),
            JsonUtils.pojoToJson(JsonUtils.deepCopy(task, Task.class).withAbout(null)),
            task.getFullyQualifiedName());
    tasks.addRelationship(
        definition.getId(),
        taskId,
        Entity.ONTOLOGY_RELEASE,
        Entity.TASK,
        Relationship.MENTIONED_IN);
    return new OntologyReviewFixture(tasks, task, root.getId());
  }

  public Task cancel() {
    return tasks
        .update(
            null,
            task,
            JsonUtils.deepCopy(task, Task.class)
                .withStatus(TaskEntityStatus.Cancelled)
                .withResolution(new TaskResolution().withType(TaskResolutionType.Cancelled)),
            "admin")
        .getEntity();
  }

  /** Deletes every row {@link #create} stored, so the live database keeps none of them. */
  public void delete() {
    CollectionDAO dao = Entity.getCollectionDAO();
    UUID releaseId = task.getAbout().getId();
    dao.relationshipDAO()
        .delete(
            releaseId,
            Entity.ONTOLOGY_RELEASE,
            task.getId(),
            Entity.TASK,
            Relationship.MENTIONED_IN.ordinal());
    // The row-count form: a test may already have removed a row, and cleanup must not fail it.
    dao.taskDAO().delete(dao.taskDAO().getTableName(), task.getId());
    dao.ontologyReleaseDAO().delete(dao.ontologyReleaseDAO().getTableName(), releaseId);
    dao.ontologyEntityDAO().delete(dao.ontologyEntityDAO().getTableName(), ontologyId);
  }

  public OntologyRelease definition() {
    return Entity.getCollectionDAO().ontologyReleaseDAO().findEntityById(task.getAbout().getId());
  }

  public Task storedTask() {
    return Entity.getCollectionDAO().taskDAO().findEntityById(task.getId());
  }
}
