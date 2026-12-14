package org.openmetadata.service.resources.events;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import org.openmetadata.schema.api.events.ChangeEventConsumer;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.consumer.api.ConsumerDirectory;
import org.openmetadata.service.events.consumer.api.ConsumerDirectory.ConsumerView;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.bootstrap.ConsumerRuntimeAssembly;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;

/**
 * The change event consumers as operators see and steer them: every system consumer, alert and
 * consumer another distribution adds, with its position, lag, last turn and paused flag. Pausing
 * a consumer stops every server from taking it; its turn in progress finishes.
 */
@Path("/v1/events/consumers")
@Tag(
    name = "Events",
    description =
        "The change event consumers: system consumers such as the audit log writer and the"
            + " governance workflow dispatcher, and every alert.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "changeEventConsumers")
public class ChangeEventConsumerResource {
  private final Authorizer authorizer;

  public static class ConsumerList extends ResultList<ChangeEventConsumer> {
    @SuppressWarnings("unused") /* Required for tests */
    public ConsumerList() {}

    public ConsumerList(List<ChangeEventConsumer> data) {
      super(data);
    }
  }

  public ChangeEventConsumerResource(Authorizer authorizer) {
    this.authorizer = authorizer;
  }

  @GET
  @Operation(
      operationId = "listChangeEventConsumers",
      summary = "List the change event consumers",
      description =
          "Every consumer with its position, its lag as the answering server last scanned it,"
              + " whether a turn of it is running, whether it is paused, its last turn, and whether"
              + " the answering server can run it.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The consumers",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ConsumerList.class)))
      })
  public ConsumerList list(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return new ConsumerList(
        directory().consumers().stream().map(ChangeEventConsumerResource::toConsumer).toList());
  }

  @PUT
  @Path("/{key}/pause")
  @Operation(
      operationId = "pauseChangeEventConsumer",
      summary = "Pause a change event consumer",
      description =
          "No server takes the consumer until it is resumed; its turn in progress finishes.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The paused consumer",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEventConsumer.class))),
        @ApiResponse(responseCode = "404", description = "No consumer has this key")
      })
  public ChangeEventConsumer pause(
      @Context SecurityContext securityContext,
      @Parameter(description = "The consumer's key") @PathParam("key") String key) {
    return setPaused(securityContext, key, true);
  }

  @PUT
  @Path("/{key}/resume")
  @Operation(
      operationId = "resumeChangeEventConsumer",
      summary = "Resume a paused change event consumer",
      description = "The next scan finds the consumer's work and a server takes it.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The resumed consumer",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEventConsumer.class))),
        @ApiResponse(responseCode = "404", description = "No consumer has this key")
      })
  public ChangeEventConsumer resume(
      @Context SecurityContext securityContext,
      @Parameter(description = "The consumer's key") @PathParam("key") String key) {
    return setPaused(securityContext, key, false);
  }

  private ChangeEventConsumer setPaused(
      SecurityContext securityContext, String key, boolean paused) {
    authorizer.authorizeAdmin(securityContext);
    ConsumerKey consumer = new ConsumerKey(key);
    requireKnown(consumer);
    ConsumerRuntimeAssembly.states(Entity.getJdbi()).setPaused(consumer, paused);
    return toConsumer(requireKnown(consumer));
  }

  private static ConsumerView requireKnown(ConsumerKey key) {
    return directory()
        .consumer(key)
        .orElseThrow(() -> new NotFoundException("No change event consumer " + key.value()));
  }

  private static ConsumerDirectory directory() {
    return ConsumerRuntimeAssembly.directory();
  }

  private static ChangeEventConsumer toConsumer(ConsumerView view) {
    return new ChangeEventConsumer()
        .withKey(view.key().value())
        .withPriority(
            view.priority() == Priority.SYSTEM
                ? ChangeEventConsumer.Priority.SYSTEM
                : ChangeEventConsumer.Priority.STANDARD)
        .withKind(kindOf(view))
        .withRunnable(view.runnable())
        .withPosition(view.position().isPresent() ? view.position().getAsLong() : null)
        .withLagEvents(view.lagEvents())
        .withLagSeconds(view.lagAge().toSeconds())
        .withRunning(view.running())
        .withPaused(view.paused())
        .withLastTurnEndedAt(
            view.lastTurn().map(turn -> turn.endedAt().toEpochMilli()).orElse(null))
        .withLastTurnBy(view.lastTurn().map(turn -> turn.server()).orElse(null));
  }

  // A consumer this server cannot build has no known kind.
  private static ChangeEventConsumer.Kind kindOf(ConsumerView view) {
    ChangeEventConsumer.Kind kind =
        view.timed() ? ChangeEventConsumer.Kind.TIMED : ChangeEventConsumer.Kind.LOG;
    return view.runnable() ? kind : null;
  }
}
