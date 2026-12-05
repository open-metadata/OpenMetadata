package org.openmetadata.service.resources.system;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.settings.SettingsType.APP_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.AUTHENTICATION_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.AUTHORIZER_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.GLOSSARY_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.GLOSSARY_TERM_RELATION_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.LINEAGE_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.MCP_CONFIGURATION;
import static org.openmetadata.schema.settings.SettingsType.SEARCH_SETTINGS;
import static org.openmetadata.schema.settings.SettingsType.SPARQL_QUERY_SETTINGS;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.MCPConfiguration;
import org.openmetadata.schema.api.mcp.MCPToolPolicy;
import org.openmetadata.schema.api.mcp.MCPToolStatus;
import org.openmetadata.schema.api.rdf.SavedSparqlQuery;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.auth.EmailRequest;
import org.openmetadata.schema.configuration.EntityRulesSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationSettings;
import org.openmetadata.schema.configuration.GlossaryTermRelationType;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.configuration.SparqlQuerySettings;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.AdoptDeploymentConfigRequest;
import org.openmetadata.schema.system.FieldError;
import org.openmetadata.schema.system.SecurityValidationResponse;
import org.openmetadata.schema.system.SettingSource;
import org.openmetadata.schema.system.SettingsSourceResponse;
import org.openmetadata.schema.system.TestLoginCredentialsRequest;
import org.openmetadata.schema.system.TestLoginResult;
import org.openmetadata.schema.system.TestLoginSession;
import org.openmetadata.schema.system.TestLoginStartRequest;
import org.openmetadata.schema.system.TestLoginTokenRequest;
import org.openmetadata.schema.system.ValidationResponse;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationshipTypeUsage;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.schema.util.EntitiesCount;
import org.openmetadata.schema.util.ServicesCount;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.apps.bundles.mcp.McpToolRegistry;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CacheMetrics;
import org.openmetadata.service.cache.CacheProvider;
import org.openmetadata.service.config.source.LocalSettingsRefresher;
import org.openmetadata.service.config.source.SettingsSecrets;
import org.openmetadata.service.config.source.SettingsSourceService;
import org.openmetadata.service.exception.AuthenticationException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.exception.SettingsManagedByEnvironmentException;
import org.openmetadata.service.exception.SystemSettingsException;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.RelationshipTypeRepository;
import org.openmetadata.service.jdbi3.StoredSecurityConfiguration;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.mcp.McpConfigurationStore;
import org.openmetadata.service.mcp.McpConfigurationVersion;
import org.openmetadata.service.monitoring.LatencyPhase;
import org.openmetadata.service.ontology.LegacyRelationshipTypeMapper;
import org.openmetadata.service.ontology.LegacyRelationshipTypeSynchronizer;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.rules.LogicOps;
import org.openmetadata.service.search.fitness.SearchClusterFitnessAnalyzer;
import org.openmetadata.service.search.fitness.SearchClusterFitnessReport;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.IdentityEndpoint;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.auth.ActiveProviderValidator;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;
import org.openmetadata.service.security.auth.TestLoginCandidates;
import org.openmetadata.service.security.auth.TestLoginRoundTrip;
import org.openmetadata.service.security.auth.TestLoginService;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.GlossaryTermRelationSettingsUtil;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.email.EmailUtil;

@Path("/v1/system")
@Tag(name = "System", description = "APIs related to System configuration and settings.")
@Hidden
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "system")
@Slf4j
@LatencyPhase
public class SystemResource {
  public static final String COLLECTION_PATH = "/v1/system";
  private static final long SEARCH_FITNESS_TIMEOUT_SECONDS = 30;
  private static final String ENTITY_RULES_LIST_POINTER = "/entitySemantics";

  // Settings that hold no secrets and that the UI must read to render entity pages for every
  // authenticated user — glossary term relation types populate the Related Terms dropdown and the
  // ontology explorer legend. Creating, updating and deleting them stays admin-only.
  private static final Set<String> USER_READABLE_SETTINGS =
      Set.of(
          LINEAGE_SETTINGS.value().toLowerCase(Locale.ROOT),
          GLOSSARY_TERM_RELATION_SETTINGS.value().toLowerCase(Locale.ROOT),
          GLOSSARY_SETTINGS.value().toLowerCase(Locale.ROOT),
          // appConfiguration is read by every user at boot (fallback-chain resolution),
          // not just admins; PATCH remains admin-only.
          APP_CONFIGURATION.value().toLowerCase(Locale.ROOT));
  private static final ExecutorService SEARCH_FITNESS_EXECUTOR =
      Executors.newFixedThreadPool(
          2,
          runnable -> {
            Thread thread = new Thread(runnable, "search-fitness-analyzer");
            thread.setDaemon(true);
            return thread;
          });
  private final SystemRepository systemRepository;
  private final Authorizer authorizer;
  private OpenMetadataApplicationConfig applicationConfig;
  private SearchSettings defaultSearchSettingsCache = new SearchSettings();
  private final SearchSettingsHandler searchSettingsHandler = new SearchSettingsHandler();

  public SystemResource(Authorizer authorizer) {
    this.systemRepository = Entity.getSystemRepository();
    this.authorizer = authorizer;
  }

  public void initialize(OpenMetadataApplicationConfig config) {
    this.applicationConfig = config;
  }

  public static class SettingsList extends ResultList<Settings> {
    /* Required for serde */
  }

  public SearchSettings readDefaultSearchSettings() {
    if (defaultSearchSettingsCache != null) {
      try {
        List<String> jsonDataFiles =
            EntityUtil.getJsonDataResources(".*json/data/settings/searchSettings.json$");
        if (!jsonDataFiles.isEmpty()) {
          String json =
              CommonUtil.getResourceAsStream(
                  EntityRepository.class.getClassLoader(), jsonDataFiles.get(0));
          defaultSearchSettingsCache = JsonUtils.readValue(json, SearchSettings.class);
        } else {
          throw new IllegalArgumentException("Default search settings file not found.");
        }
      } catch (IOException e) {
        LOG.error("Failed to read default search settings. Message: {}", e.getMessage(), e);
      }
    }
    return defaultSearchSettingsCache;
  }

  public SearchSettings loadDefaultSearchSettings(boolean force) {
    SearchSettings searchSettings = readDefaultSearchSettings();
    if (!force) {
      Settings existingSettings =
          systemRepository.getConfigWithKey(String.valueOf(SEARCH_SETTINGS));
      if (existingSettings != null && existingSettings.getConfigValue() != null) {
        SearchSettings existingSearchSettings = (SearchSettings) existingSettings.getConfigValue();
        if (existingSearchSettings.getGlobalSettings() != null) {
          return searchSettings;
        }
      }
    }
    Settings settings =
        new Settings().withConfigType(SettingsType.SEARCH_SETTINGS).withConfigValue(searchSettings);
    systemRepository.createOrUpdate(settings);
    LOG.info("Default searchSettings loaded successfully.");
    return searchSettings;
  }

  @GET
  @Path("/settings")
  @Operation(
      operationId = "listSettings",
      summary = "List all settings",
      description = "Get a list of all OpenMetadata settings",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SettingsList.class)))
      })
  public ResultList<Settings> list(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    ResultList<Settings> allConfigs = systemRepository.listAllConfigs();

    // Filter out authenticationConfiguration and authorizerConfiguration
    List<Settings> filteredSettings = new ArrayList<>();
    if (allConfigs != null && allConfigs.getData() != null) {
      for (Settings setting : allConfigs.getData()) {
        if (setting.getConfigType() != AUTHENTICATION_CONFIGURATION
            && setting.getConfigType() != AUTHORIZER_CONFIGURATION) {
          filteredSettings.add(forResponse(setting));
        }
      }
    }

    return new ResultList<>(filteredSettings, null, null, filteredSettings.size());
  }

  @GET
  @Path("/settings/{name}")
  @Operation(
      operationId = "getSetting",
      summary = "Get a setting",
      description = "Get a OpenMetadata Settings",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Settings getSettingByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the setting", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    String settingName = canonicalSettingName(name);
    // Restrict access to authentication and authorizer configurations
    if (settingName.equals(AUTHENTICATION_CONFIGURATION.value())
        || settingName.equals(AUTHORIZER_CONFIGURATION.value())) {
      throw new SystemSettingsException(
          "Access to authentication and authorizer configurations is not allowed through this endpoint");
    }

    if (!isUserReadableSetting(settingName)) {
      authorizer.authorizeAdmin(securityContext);
    }
    Settings settings = systemRepository.getConfigWithKey(settingName);
    // The lookup compares with the database collation, which on MySQL ignores accents, so it can
    // answer with a row of another name than the one the checks above were made for.
    if (settings != null
        && settings.getConfigType() != null
        && !settings.getConfigType().value().equals(settingName)) {
      throw new SystemSettingsException(String.format("Setting %s was not found", name));
    }
    return forResponse(settings);
  }

  /** The defined setting name {@code name} refers to, ignoring case; any other name unchanged. */
  private static String canonicalSettingName(String name) {
    return Arrays.stream(SettingsType.values())
        .map(SettingsType::value)
        .filter(value -> SecurityUtil.sameIdentifier(value, name))
        .findFirst()
        .orElse(name);
  }

  /** The persisted search settings, so validation can tell a newly added highlight field from one this cluster already carried. */
  private SearchSettings storedSearchSettings() {
    SearchSettings result = null;
    Settings stored = systemRepository.getConfigWithKey(SettingsType.SEARCH_SETTINGS.value());
    if (stored != null && stored.getConfigValue() != null) {
      result = JsonUtils.convertValue(stored.getConfigValue(), SearchSettings.class);
    }
    return result;
  }

  /**
   * Derives {@code allowedFields[].highlight} from the index mapping on the way out.
   *
   * <p>Annotating on read rather than at seed time is deliberate: the stored settings are written by
   * several paths — {@code SettingsCache.initialize} loads the seed itself, and older clusters
   * persisted their settings before this flag existed — so anything that relies on the stored value
   * being annotated is one new write path away from serving {@code false} for every field, which
   * would disable every highlight toggle in the UI. Derived here, the served flag is correct
   * regardless of what is in the database.
   *
   * <p>Which makes this a response-boundary concern, not a read-path one, and it must be applied at
   * <em>every</em> boundary that hands back searchSettings — the same way {@code EntityResource}
   * stamps {@code href} on create/update/patch/delete and not just on GET. Annotating only the
   * single-setting GET is what shipped first, and it left the save path serving {@code false} for
   * every field: the UI writes the PUT response straight into app state, so one Save greyed out
   * every highlight toggle on the page until the next reload.
   *
   * <p>Always annotates a copy. In-place would be a live hazard rather than a stylistic one:
   * {@code mergeSearchSettings} hands the merged settings the default's own {@code allowedFields}
   * list, so mutating it would write the derived flag onto {@code defaultSearchSettingsCache} and
   * leak it into every later read.
   */
  private Settings forResponse(Settings settings) {
    Settings result = settings;
    if (settings != null
        && settings.getConfigType() == SettingsType.SEARCH_SETTINGS
        && settings.getConfigValue() != null) {
      SearchSettings searchSettings =
          JsonUtils.convertValue(settings.getConfigValue(), SearchSettings.class);
      searchSettingsHandler.annotateHighlightableFields(searchSettings);
      result =
          new Settings().withConfigType(settings.getConfigType()).withConfigValue(searchSettings);
    }
    return result;
  }

  /** {@link #forResponse(Settings)} for the write paths, which return an already-built response. */
  private Response forResponse(Response response) {
    Response result = response;
    if (response.getEntity() instanceof Settings settings) {
      result = Response.fromResponse(response).entity(forResponse(settings)).build();
    }
    return result;
  }

  /** {@link #forResponse(Settings)} for the reset path, which returns a bare {@link SearchSettings}. */
  private SearchSettings forResponse(SearchSettings searchSettings) {
    SearchSettings result = JsonUtils.deepCopy(searchSettings, SearchSettings.class);
    searchSettingsHandler.annotateHighlightableFields(result);
    return result;
  }

  @GET
  @Path("/settings/glossaryTermRelationSettings/relationTypes")
  @Operation(
      operationId = "listGlossaryTermRelationTypes",
      summary = "List glossary term relation types",
      description =
          "Get a paginated list of configured glossary term relation types. Readable by any "
              + "authenticated user; only admins can create, update or delete relation types.")
  public ResultList<GlossaryTermRelationType> listGlossaryTermRelationTypes(
      @Context SecurityContext securityContext,
      @Parameter(description = "Limit records. (1 to 100, default = 15)")
          @DefaultValue("15")
          @QueryParam("limit")
          @Min(1)
          @Max(100)
          int limit,
      @Parameter(description = "Offset records. (0 or greater, default = 0)")
          @DefaultValue("0")
          @QueryParam("offset")
          @Min(0)
          @Max(1000000)
          int offset) {
    List<GlossaryTermRelationType> relationTypes =
        SettingsCache.getSetting(
                GLOSSARY_TERM_RELATION_SETTINGS, GlossaryTermRelationSettings.class)
            .getRelationTypes();
    if (relationTypes == null) {
      relationTypes = List.of();
    }

    int total = relationTypes.size();
    int fromIndex = Math.min(offset, total);
    int toIndex = Math.min(fromIndex + limit, total);
    List<GlossaryTermRelationType> page =
        new ArrayList<>(relationTypes.subList(fromIndex, toIndex));

    return new ResultList<>(page, offset, limit, total);
  }

  @POST
  @Path("/settings/glossaryTermRelationSettings/relationTypes")
  @Operation(
      operationId = "createGlossaryTermRelationType",
      summary = "Create a glossary term relation type")
  public Response createGlossaryTermRelationType(
      @Context SecurityContext securityContext, @Valid GlossaryTermRelationType relationType) {
    authorizer.authorizeAdmin(securityContext);
    if (relationType == null || nullOrEmpty(relationType.getName())) {
      throw new BadRequestException("The relation type name is required.");
    }

    relationType.setIsSystemDefined(false);
    GlossaryTermRelationSettingsUtil.normalize(relationType);
    JsonValue relationTypeJson = JsonUtils.readJson(JsonUtils.pojoToJson(relationType));
    JsonPatch patch = Json.createPatchBuilder().add("/relationTypes/-", relationTypeJson).build();

    systemRepository.patchSetting(GLOSSARY_TERM_RELATION_SETTINGS.value(), patch);
    return Response.status(Response.Status.CREATED).entity(relationType).build();
  }

  @PUT
  @Path("/settings/glossaryTermRelationSettings/relationTypes/{name}")
  @Operation(
      operationId = "updateGlossaryTermRelationType",
      summary = "Update a glossary term relation type")
  public Response updateGlossaryTermRelationType(
      @Context SecurityContext securityContext,
      @PathParam("name") String name,
      @Valid GlossaryTermRelationType relationType) {
    authorizer.authorizeAdmin(securityContext);
    if (relationType == null || nullOrEmpty(relationType.getName())) {
      throw new BadRequestException("The relation type name is required.");
    }
    GlossaryTermRelationSettings currentSettings = getGlossaryTermRelationSettings();
    int relationTypeIndex = findRelationTypeIndex(currentSettings, name);
    GlossaryTermRelationType existing = currentSettings.getRelationTypes().get(relationTypeIndex);
    if (Boolean.TRUE.equals(existing.getIsSystemDefined())) {
      throw new SystemSettingsException("System-defined relation types cannot be updated.");
    }
    if (!name.equals(relationType.getName())) {
      throw new BadRequestException("The relation type name cannot be changed.");
    }

    relationType.setIsSystemDefined(false);
    GlossaryTermRelationSettingsUtil.normalize(relationType);
    String relationTypePath = "/relationTypes/" + relationTypeIndex;
    JsonPatch patch =
        Json.createPatchBuilder()
            .test(relationTypePath + "/name", existing.getName())
            .replace(relationTypePath, JsonUtils.readJson(JsonUtils.pojoToJson(relationType)))
            .build();

    systemRepository.patchSetting(GLOSSARY_TERM_RELATION_SETTINGS.value(), patch);
    return Response.ok(relationType).build();
  }

  @DELETE
  @Path("/settings/glossaryTermRelationSettings/relationTypes/{name}")
  @Operation(
      operationId = "deleteGlossaryTermRelationType",
      summary = "Delete a glossary term relation type")
  public Response deleteGlossaryTermRelationType(
      @Context SecurityContext securityContext, @PathParam("name") String name) {
    authorizer.authorizeAdmin(securityContext);
    GlossaryTermRelationSettings currentSettings = getGlossaryTermRelationSettings();
    int relationTypeIndex = findRelationTypeIndex(currentSettings, name);
    GlossaryTermRelationType existing = currentSettings.getRelationTypes().get(relationTypeIndex);
    if (Boolean.TRUE.equals(existing.getIsSystemDefined())) {
      throw new SystemSettingsException("System-defined relation types cannot be deleted.");
    }

    GlossaryTermRepository glossaryTermRepository =
        (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM);
    int usageCount =
        relationTypeUsage(existing.getName(), glossaryTermRepository.getRelationTypeUsageCounts());
    if (usageCount > 0) {
      throw new SystemSettingsException(
          String.format(
              "Cannot delete relation type %s (%d usage%s).",
              existing.getName(), usageCount, usageCount == 1 ? "" : "s"));
    }

    String relationTypePath = "/relationTypes/" + relationTypeIndex;
    JsonPatch patch =
        Json.createPatchBuilder()
            .test(relationTypePath + "/name", existing.getName())
            .remove(relationTypePath)
            .build();
    systemRepository.patchSetting(GLOSSARY_TERM_RELATION_SETTINGS.value(), patch);

    return Response.noContent().build();
  }

  @GET
  @Path("/settings/entityRulesSettings/{entityType}")
  @Operation(
      operationId = "getEntityRulesSetting",
      summary = "Get a setting for an entity type",
      description = "Get the list of available entity rules settings for a given entity type",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public List<SemanticsRule> getEntityRulesSettingByType(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Entity Type", schema = @Schema(type = "string"))
          @PathParam("entityType")
          String entityType) {
    return SettingsCache.getSetting(SettingsType.ENTITY_RULES_SETTINGS, EntityRulesSettings.class)
        .getEntitySemantics()
        .stream()
        .filter(SemanticsRule::getEnabled)
        .filter(
            rule ->
                rule.getEntityType() == null || rule.getEntityType().equalsIgnoreCase(entityType))
        .filter(
            rule ->
                nullOrEmpty(rule.getIgnoredEntities())
                    || !rule.getIgnoredEntities().contains(entityType))
        .toList();
  }

  @PATCH
  @Path("/settings/entityRulesSettings/rules/{ruleName}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(
      operationId = "patchEntityRule",
      summary = "Patch one Data Asset Rule",
      description =
          "Update one Data Asset Rule, found by name, using JsonPatch. Paths are relative to the "
              + "rule (for example /enabled), so rules the caller never read are preserved. The "
              + "patch may not rename, add or remove rules. The write uses compare-and-set: if the "
              + "stored rules changed while the server applied the patch, the request fails with "
              + "412 Precondition Failed instead of overwriting the newer value.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"),
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Updated Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class))),
        @ApiResponse(
            responseCode = "400",
            description = "Invalid patch, or a patch that renames, adds or removes rules"),
        @ApiResponse(responseCode = "404", description = "Rule not found"),
        @ApiResponse(
            responseCode = "412",
            description = "The stored rules changed while the patch was applied")
      })
  public Response patchEntityRule(
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the rule to patch", schema = @Schema(type = "string"))
          @PathParam("ruleName")
          String ruleName,
      @RequestBody(
              description = "JsonPatch with operations relative to the rule",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {@ExampleObject("[{op:replace, path:/enabled, value:false}]")}))
          JsonPatch patch) {
    authorizer.authorizeAdmin(securityContext);
    return forResponse(
        systemRepository.patchSettingItem(
            SettingsType.ENTITY_RULES_SETTINGS, ENTITY_RULES_LIST_POINTER, ruleName, patch));
  }

  @GET
  @Path("/search/nlq")
  @Operation(
      operationId = "",
      summary = "Check if Nlq is enabled in elastic search setting",
      description = "Check if Nlq is enabled in elastic search setting",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Boolean Nlq Service",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Response checkSearchSettings(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    return Response.ok().entity(isNaturalLanguageSearchEnabled()).build();
  }

  /**
   * Natural language search is served by a distribution-specific endpoint, not by OpenMetadata, so
   * this reflects the operator's {@code elasticsearch.naturalLanguageSearch.enabled} setting only.
   * OpenMetadata does not expose that setting, leaving it disabled.
   */
  private boolean isNaturalLanguageSearchEnabled() {
    ElasticSearchConfiguration searchConfig = applicationConfig.getElasticSearchConfiguration();
    NaturalLanguageSearchConfiguration nlqConfig =
        searchConfig != null ? searchConfig.getNaturalLanguageSearch() : null;
    return nlqConfig != null && Boolean.TRUE.equals(nlqConfig.getEnabled());
  }

  @GET
  @Path("/search/fitness")
  @Hidden
  @Operation(
      operationId = "getSearchClusterFitness",
      hidden = true,
      summary = "Diagnose whether the search cluster is sized for current data",
      description =
          "Internal admin-only diagnostic. Returns a structured fitness report covering cluster "
              + "status, per-index data footprint (size + average doc bytes), disk watermarks, "
              + "heap/CPU, thread-pool rejections, circuit breaker trips, shard layout, and "
              + "capacity recommendations. Not part of the public API surface.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Search cluster fitness report",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchClusterFitnessReport.class)))
      })
  public Response getSearchClusterFitness(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    SearchClusterFitnessAnalyzer analyzer =
        new SearchClusterFitnessAnalyzer(Entity.getSearchRepository());
    SearchClusterFitnessReport report = computeFitnessWithTimeout(analyzer);
    return Response.ok().entity(report).build();
  }

  private SearchClusterFitnessReport computeFitnessWithTimeout(
      SearchClusterFitnessAnalyzer analyzer) {
    Future<SearchClusterFitnessReport> future = SEARCH_FITNESS_EXECUTOR.submit(analyzer::analyze);
    try {
      return future.get(SEARCH_FITNESS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (TimeoutException e) {
      future.cancel(true);
      throw new ServiceUnavailableException(
          "Search cluster fitness analysis exceeded "
              + SEARCH_FITNESS_TIMEOUT_SECONDS
              + "s — the cluster is slow or unreachable. Try again or inspect the cluster directly.");
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new UnhandledServerException("Search cluster fitness analysis was interrupted");
    } catch (ExecutionException e) {
      Throwable cause = e.getCause() != null ? e.getCause() : e;
      throw new UnhandledServerException(
          "Search cluster fitness analysis failed: " + cause.getMessage(), cause);
    }
  }

  @GET
  @Path("/settings/profilerConfiguration")
  @Operation(
      operationId = "getProfilerConfigurationSetting",
      summary = "Get profiler configuration setting",
      description = "Get a profiler configuration Settings",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Settings getProfilerConfigurationSetting(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    // One global setting, so one resource decides it: a caller-chosen type would let a policy on
    // tables be stepped around by asking as another type.
    ResourceContext resourceContext = new ResourceContext(Entity.TABLE);
    OperationContext operationContext =
        new OperationContext(Entity.TABLE, MetadataOperation.VIEW_PROFILER_GLOBAL_CONFIGURATION);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    return systemRepository.getConfigWithKey(SettingsType.PROFILER_CONFIGURATION.value());
  }

  @GET
  @Path("/settings/customLogicOps")
  @Operation(
      operationId = "getCustomLogicOps",
      summary = "Get a list of custom JSON logic operations",
      description = "Get a list of custom JSON logic operations used in rules",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Custom Logic Operations Keys as Strings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Response getCustomLogicOps(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    return Response.ok().entity(LogicOps.getCustomOpsKeys()).build();
  }

  @GET
  @Path("/settings/source")
  @Operation(
      operationId = "getSettingsSource",
      summary = "Where settings take their values from",
      description =
          "For each setting that exists both in the deployment configuration and in the database: "
              + "its source (AUTO, ENV or DB), the fields the deployment owns, and the deployment "
              + "values the stored setting overrides.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings source",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SettingsSourceResponse.class)))
      })
  public SettingsSourceResponse getSettingsSource(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return settingsSourceService().status();
  }

  @POST
  @Path("/settings/source/{configType}/adopt")
  @IdentityEndpoint
  @Operation(
      operationId = "adoptDeploymentConfig",
      summary = "Use the deployment configuration for stored settings",
      description =
          "Replaces stored values of a setting with the values from the deployment configuration. "
              + "Without paths, every field listed as overridden is replaced.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings source after the change",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SettingSource.class))),
        @ApiResponse(
            responseCode = "409",
            description = "The deployment configuration already owns the setting")
      })
  public SettingSource adoptDeploymentConfig(
      @Context SecurityContext securityContext,
      @Parameter(description = "Setting to change", schema = @Schema(type = "string"))
          @PathParam("configType")
          String configType,
      AdoptDeploymentConfigRequest request) {
    authorizer.authorizeAdmin(securityContext);
    SettingsType settingsType = SettingsType.fromValue(configType);
    SettingsSourceService service = settingsSourceService();
    service.adopt(
        settingsType,
        request == null ? null : request.getPaths(),
        SecurityUtil.getUserName(securityContext));
    return service
        .status(settingsType)
        .orElseThrow(() -> new NotFoundException(configType + " has no deployment configuration"));
  }

  private SettingsSourceService settingsSourceService() {
    return new SettingsSourceService(
        Entity.getCollectionDAO().systemDAO(),
        systemRepository,
        new LocalSettingsRefresher(),
        McpConfigurationStore.create());
  }

  @PUT
  @Path("/settings")
  @Operation(
      operationId = "createOrUpdate",
      summary = "Update setting",
      description = "Update existing settings",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Response createOrUpdateSetting(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid Settings settingName) {
    // Restrict updating authentication and authorizer configurations
    if (settingName.getConfigType() == AUTHENTICATION_CONFIGURATION
        || settingName.getConfigType() == AUTHORIZER_CONFIGURATION) {
      throw new SystemSettingsException(
          "Access to authentication and authorizer configurations is not allowed through"
              + " this endpoint");
    }

    authorizer.authorizeAdmin(securityContext);
    if (settingName.getConfigType() == MCP_CONFIGURATION) {
      JsonNode configNode = JsonUtils.valueToTree(settingName.getConfigValue());
      if (configNode == null || !configNode.isObject()) {
        throw new BadRequestException("MCP configuration payload must be a JSON object");
      }
      MCPConfiguration saved =
          McpConfigurationStore.create()
              .replaceViaSettingsApi(
                  toMcpConfiguration(configNode), SecurityUtil.getUserName(securityContext));
      return mcpSettingsResponse(saved);
    }
    if (SettingsType.SEARCH_SETTINGS
        .value()
        .equalsIgnoreCase(settingName.getConfigType().toString())) {
      SearchSettings defaultSearchSettings = loadDefaultSearchSettings(false);
      SearchSettings incomingSearchSettings =
          JsonUtils.convertValue(settingName.getConfigValue(), SearchSettings.class);
      searchSettingsHandler.validateGlobalSettings(incomingSearchSettings.getGlobalSettings());
      searchSettingsHandler.validateHighlightFields(incomingSearchSettings, storedSearchSettings());
      SearchSettings mergedSettings =
          searchSettingsHandler.mergeSearchSettings(defaultSearchSettings, incomingSearchSettings);
      settingName.setConfigValue(mergedSettings);
    }

    LegacyRelationshipTypeUpdate relationshipTypeUpdate = null;
    if (GLOSSARY_TERM_RELATION_SETTINGS
        .value()
        .equalsIgnoreCase(settingName.getConfigType().toString())) {
      GlossaryTermRelationSettings relationSettings =
          JsonUtils.convertValue(settingName.getConfigValue(), GlossaryTermRelationSettings.class);
      GlossaryTermRelationSettingsUtil.normalize(relationSettings);
      GlossaryTermRelationSettingsUtil.validateUniqueNames(relationSettings);
      settingName.setConfigValue(relationSettings);
      validateGlossaryTermRelationSettingsUpdate(settingName);
      relationshipTypeUpdate = relationshipTypeUpdate(relationSettings);
    }
    if (SPARQL_QUERY_SETTINGS.value().equalsIgnoreCase(settingName.getConfigType().toString())) {
      SparqlQuerySettings querySettings =
          JsonUtils.convertValue(settingName.getConfigValue(), SparqlQuerySettings.class);
      validateSparqlQuerySettings(querySettings);
      settingName.setConfigValue(querySettings);
    }
    Response response = systemRepository.createOrUpdate(settingName);
    SettingsCache.invalidateSettings(settingName.getConfigType().value());
    synchronizeRelationshipTypes(
        relationshipTypeUpdate, uriInfo, securityContext, response.getStatusInfo().getFamily());

    return forResponse(response);
  }

  private LegacyRelationshipTypeUpdate relationshipTypeUpdate(
      GlossaryTermRelationSettings updated) {
    return new LegacyRelationshipTypeUpdate(previousRelationshipTypeSettings(), updated);
  }

  private GlossaryTermRelationSettings previousRelationshipTypeSettings() {
    Settings previousSetting =
        systemRepository.getConfigWithKey(GLOSSARY_TERM_RELATION_SETTINGS.value());
    return previousSetting == null
        ? new GlossaryTermRelationSettings().withRelationTypes(List.of())
        : JsonUtils.convertValue(
            previousSetting.getConfigValue(), GlossaryTermRelationSettings.class);
  }

  private static LegacyRelationshipTypeUpdate patchedRelationshipTypeUpdate(
      GlossaryTermRelationSettings previous, Response response) {
    LegacyRelationshipTypeUpdate update = null;
    if (previous != null && response.getEntity() instanceof Settings settings) {
      GlossaryTermRelationSettings updated =
          JsonUtils.convertValue(settings.getConfigValue(), GlossaryTermRelationSettings.class);
      update = new LegacyRelationshipTypeUpdate(previous, updated);
    }
    return update;
  }

  private static boolean isRelationshipTypeSetting(String settingName) {
    return GLOSSARY_TERM_RELATION_SETTINGS.value().equalsIgnoreCase(settingName);
  }

  private static void synchronizeRelationshipTypes(
      LegacyRelationshipTypeUpdate update,
      UriInfo uriInfo,
      SecurityContext securityContext,
      Response.Status.Family responseFamily) {
    if (update != null && responseFamily == Response.Status.Family.SUCCESSFUL) {
      RelationshipTypeRepository repository =
          (RelationshipTypeRepository) Entity.getEntityRepository(Entity.RELATIONSHIP_TYPE);
      LegacyRelationshipTypeSynchronizer synchronizer =
          new LegacyRelationshipTypeSynchronizer(repository);
      synchronizer.synchronize(
          update.previous(),
          update.updated(),
          uriInfo,
          securityContext.getUserPrincipal().getName());
    }
  }

  @PUT
  @Path("/settings/reset/{name}")
  @Operation(
      operationId = "resetSettingToDefault",
      summary = "Reset a setting to default",
      description = "Reset the specified setting to its default value.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Settings reset to default",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Settings.class)))
      })
  public Response resetSettingToDefault(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the setting", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    // Restrict resetting authentication and authorizer configurations
    if (name.equalsIgnoreCase(AUTHENTICATION_CONFIGURATION.value())
        || name.equalsIgnoreCase(AUTHORIZER_CONFIGURATION.value())) {
      throw new SystemSettingsException(
          "Access to authentication and authorizer configurations is not allowed through"
              + " this endpoint");
    }

    authorizer.authorizeAdmin(securityContext);

    if (!SettingsType.SEARCH_SETTINGS.value().equalsIgnoreCase(name)) {
      throw new SystemSettingsException("Resetting of setting '" + name + "' is not supported.");
    }
    SearchSettings settings = loadDefaultSearchSettings(true);
    return Response.ok(forResponse(settings)).build();
  }

  @PUT
  @Path("/email/test")
  @Operation(
      operationId = "sendTestEmail",
      summary = "Sends a Test Email",
      description = "Sends a Test Email with Provided Settings",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "EmailTest",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = String.class)))
      })
  public Response sendTestEmail(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid EmailRequest emailRequest) {
    if (nullOrEmpty(emailRequest.getEmail())) {
      throw new IllegalArgumentException("Email address is required.");
    }

    authorizer.authorizeAdmin(securityContext);

    try {
      EmailUtil.testConnection();
      EmailUtil.sendTestEmail(emailRequest.getEmail(), false);
    } catch (Exception ex) {
      LOG.error("Failed in sending mail. Message: {}", ex.getMessage(), ex);
      throw new UnhandledServerException(ex.getMessage());
    }

    return Response.status(Response.Status.OK).entity("Test Email Sent Successfully.").build();
  }

  @PATCH
  @Path("/settings/{settingName}")
  @Operation(
      operationId = "patchSetting",
      summary = "Patch a setting",
      description = "Update an existing Setting using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Key of the Setting", schema = @Schema(type = "string"))
          @PathParam("settingName")
          String settingName,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    // Restrict patching authentication and authorizer configurations
    if (settingName.equalsIgnoreCase(AUTHENTICATION_CONFIGURATION.value())
        || settingName.equalsIgnoreCase(AUTHORIZER_CONFIGURATION.value())) {
      throw new SystemSettingsException(
          "Access to authentication and authorizer configurations is not allowed through"
              + " this endpoint");
    }

    authorizer.authorizeAdmin(securityContext);
    if (MCP_CONFIGURATION.value().equalsIgnoreCase(canonicalSettingName(settingName))) {
      MCPConfiguration saved =
          McpConfigurationStore.create()
              .patchViaSettingsApi(patch, SecurityUtil.getUserName(securityContext));
      return mcpSettingsResponse(saved);
    }
    GlossaryTermRelationSettings previous =
        isRelationshipTypeSetting(settingName) ? previousRelationshipTypeSettings() : null;
    Response response = patchSetting(settingName, patch);
    LegacyRelationshipTypeUpdate relationshipTypeUpdate =
        patchedRelationshipTypeUpdate(previous, response);
    synchronizeRelationshipTypes(
        relationshipTypeUpdate, uriInfo, securityContext, response.getStatusInfo().getFamily());
    return forResponse(response);
  }

  private Response patchSetting(String settingName, JsonPatch patch) {
    Response response =
        isRelationshipTypeSetting(settingName)
            ? systemRepository.patchGlossaryTermRelationSettings(
                patch, this::preparePatchedRelationshipTypeSettings)
            : systemRepository.patchSetting(settingName, patch);
    return response;
  }

  private GlossaryTermRelationSettings preparePatchedRelationshipTypeSettings(
      GlossaryTermRelationSettings updated) {
    normalizeGlossaryTermRelationSettings(updated);
    Settings settings =
        new Settings().withConfigType(GLOSSARY_TERM_RELATION_SETTINGS).withConfigValue(updated);
    validateGlossaryTermRelationSettingsUpdate(settings);
    return updated;
  }

  @GET
  @Path("/entities/count")
  @Operation(
      operationId = "listEntitiesCount",
      summary = "List all entities counts",
      description = "Get a list of all entities count",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Entities Count",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntitiesCount.class)))
      })
  public EntitiesCount listEntitiesCount(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    // Catalog-wide counts ignore the caller's domain and view restrictions.
    authorizer.authorizeAdminOrBot(securityContext);
    ListFilter filter = new ListFilter(include);
    return systemRepository.getAllEntitiesCount(filter);
  }

  @GET
  @Path("/services/count")
  @Operation(
      operationId = "listServicesCount",
      summary = "List all services counts",
      description = "Get a list of all entities count",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of Services Count",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ServicesCount.class)))
      })
  public ServicesCount listServicesCount(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    authorizer.authorizeAdminOrBot(securityContext);
    ListFilter filter = new ListFilter(include);
    return systemRepository.getAllServicesCount(filter);
  }

  @GET
  @Path("/status")
  @Operation(
      operationId = "validateDeployment",
      summary = "Validate the OpenMetadata deployment",
      description =
          "Check connectivity against your database, elasticsearch/opensearch, migrations,...",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "validation OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ServicesCount.class)))
      })
  public ValidationResponse validate(@Context SecurityContext securityContext) {
    // The report names the database URL, search host and pipeline service endpoint, and each call
    // runs live probes against them, including billed embedding requests.
    authorizer.authorizeAdminOrBot(securityContext);
    return systemRepository.validateSystem(applicationConfig);
  }

  @GET
  @Path("/health")
  @Operation(
      operationId = "healthCheck",
      summary = "Health check endpoint",
      description =
          "Pure process-aliveness probe — returns 200 OK as long as the JVM can run this"
              + " handler and Jetty can serve a response. Intentionally does NOT probe the"
              + " database, search backend, cache, or any other downstream system. Coupling"
              + " the liveness probe to downstream latency creates restart loops: a slow"
              + " (but otherwise healthy) database trips the probe, kubelet kills the pod,"
              + " the new pod cold-starts and re-storms the database, and the cycle"
              + " accelerates. Killing the process never speeds up the database.\n\n"
              + "If you need DB/cache health visibility for routing decisions, use a"
              + " separate readiness probe (which doesn't trigger a pod kill) or scrape"
              + " HikariCP pool stats from the metrics endpoint.\n\n"
              + "For production, prefer the admin-port `/healthcheck` over this endpoint —"
              + " admin runs on its own thread pool insulated from API saturation.",
      responses = {@ApiResponse(responseCode = "200", description = "Service is healthy")})
  public Response healthCheck() {
    return Response.ok("OK").build();
  }

  @GET
  @Path("/security/config")
  @Operation(
      operationId = "getSecurityConfig",
      summary = "Get complete security configuration",
      description = "Get both authentication and authorization configuration",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Security Configuration",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SecurityConfiguration.class)))
      })
  public SecurityConfiguration getSecurityConfig(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    // Masked for every caller, bots included: no client needs the stored secrets back.
    return maskedCopy(SecurityConfigurationManager.getInstance().getCurrentSecurityConfig());
  }

  /** A copy with the secrets masked, as an admin reads the configuration. */
  static SecurityConfiguration maskedCopy(SecurityConfiguration config) {
    SecurityConfiguration copy =
        JsonUtils.readValue(JsonUtils.pojoToJson(config), SecurityConfiguration.class);
    if (copy.getAuthenticationConfiguration() != null) {
      SettingsSecrets.maskInPlace(
          AUTHENTICATION_CONFIGURATION, copy.getAuthenticationConfiguration());
    }
    return copy;
  }

  @PUT
  @Path("/security/config")
  @IdentityEndpoint
  @Operation(
      operationId = "updateSecurityConfig",
      summary = "Update complete security configuration",
      description = "Update both authentication and authorization configuration atomically",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Updated Security Configuration",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SecurityConfiguration.class)))
      })
  public Response updateSecurityConfig(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      SecurityConfiguration securityConfig) {
    authorizer.authorizeAdmin(securityContext);

    try {
      StoredSecurityConfiguration stored = systemRepository.getStoredSecurityConfiguration();
      SecurityConfiguration previous = configurationOf(stored);
      preserveMaskedSecuritySecrets(securityConfig, previous);
      systemRepository.assertSecurityConfigurationWritable(securityConfig);
      AuthenticationConfiguration authConfig = securityConfig.getAuthenticationConfiguration();
      validateConfigurationOfActiveProvider(securityConfig);
      requireApplicable(securityConfig);

      // Refresh publicKeyUrls from discovery for OIDC confidential clients before saving
      systemRepository.syncPublicKeyUrlsFromDiscovery(authConfig);

      storeAndApply(securityConfig, stored, previous);

      return Response.ok(getSecurityConfig(securityContext)).build();
    } catch (PreconditionFailedException e) {
      // Another save changed the configuration since it was read or while this one was applied.
      catchUpWithStoredSecurityConfiguration();
      throw e;
    } catch (WebApplicationException | SettingsManagedByEnvironmentException e) {
      // Raised before anything is written (validation, or a setting the deployment configuration
      // owns), or with what a save the server could not apply left behind. Rethrow so the mapper
      // answers with that status; a failure of the writes themselves is neither, and still
      // surfaces as a 5xx below.
      throw e;
    } catch (Exception e) {
      LOG.error("Failed to update security configuration", e);
      throw new RuntimeException("Failed to update security configuration: " + e.getMessage());
    }
  }

  private void validateConfigurationOfActiveProvider(SecurityConfiguration securityConfig) {
    ActiveProviderValidator.validate(
        securityConfig, securityConfig.getAuthenticationConfiguration());
  }

  /** The checks a save without the full validation still makes: no network is involved. */
  private void requireApplicable(SecurityConfiguration securityConfig) {
    FieldError error = systemRepository.applicabilityError(securityConfig);
    if (error != null) {
      throw new BadRequestException(
          String.format(
              "Invalid security configuration: %s: %s", error.getField(), error.getError()));
    }
  }

  /**
   * Stores {@code updated} over {@code stored}, the rows this request read, compared and set, and
   * switches the security system to it. One this server cannot apply, such as a directory that
   * refuses the bind or a keystore it cannot read, is put back to {@code previous} and refused
   * with the reason, so no server runs it, now or at its next start
   * (ADR:2026-11-12-a-security-configuration-save-applies-in-full-or-is-refused).
   */
  private void storeAndApply(
      SecurityConfiguration updated,
      StoredSecurityConfiguration stored,
      SecurityConfiguration previous) {
    StoredSecurityConfiguration written =
        stored == null
            ? systemRepository.storeSecurityConfiguration(updated)
            : systemRepository.updateSecurityConfigurationIfCurrent(updated, stored);
    SettingsCache.invalidateSettings(AUTHENTICATION_CONFIGURATION.toString());
    SettingsCache.invalidateSettings(AUTHORIZER_CONFIGURATION.toString());
    try {
      SecurityConfigurationManager.getInstance().reloadSecuritySystem();
    } catch (AuthenticationException notApplied) {
      throw refusalOf(written, stored, previous, ExceptionUtils.getRootCauseMessage(notApplied));
    }
  }

  /**
   * Undoes {@code written}, a save this server could not apply, but only while the rows still hold
   * it, and answers for what is left: 400 when it was undone, 412 when another save replaced it
   * meanwhile and was kept, 500 when undoing it failed and the refused configuration may still be
   * stored.
   */
  private WebApplicationException refusalOf(
      final StoredSecurityConfiguration written,
      final StoredSecurityConfiguration stored,
      final SecurityConfiguration previous,
      final String reason) {
    try {
      putBack(written, stored, previous);
    } catch (PreconditionFailedException savedMeanwhile) {
      LOG.warn(
          "Kept a security configuration saved while one that could not be applied ({}) was in"
              + " progress",
          reason);
      return new PreconditionFailedException(
          String.format(
              "The security configuration could not be applied (%s), and another save changed"
                  + " it meanwhile; that save was kept. Read the configuration again.",
              reason),
          savedMeanwhile);
    } catch (RuntimeException putBackFailed) {
      LOG.error(
          "A security configuration that could not be applied ({}) may still be stored: putting"
              + " the previous one back failed",
          reason,
          putBackFailed);
      return new InternalServerErrorException(
          String.format(
              "The security configuration could not be applied (%s), and putting the previous one"
                  + " back failed, so the refused configuration may still be stored. Save a"
                  + " working configuration again.",
              reason),
          putBackFailed);
    }
    return new BadRequestException(
        "The security configuration could not be applied, so it was not saved: " + reason);
  }

  /**
   * Puts the rows {@code written} replaced back as they were read. When a row was missing there
   * were none to put back, so the configuration this server runs, {@code previous}, is stored as
   * any other write is.
   */
  private void putBack(
      final StoredSecurityConfiguration written,
      final StoredSecurityConfiguration stored,
      final SecurityConfiguration previous) {
    if (stored == null) {
      systemRepository.updateSecurityConfigurationIfCurrent(previous, written);
    } else {
      systemRepository.restoreSecurityConfigurationIfCurrent(stored, written);
    }
  }

  /**
   * Applies what another save stored while this one was in progress, so the admin's next read
   * shows it. The conflict is what the caller has to learn about, so a failure to apply that save
   * here is logged rather than answered.
   */
  private static void catchUpWithStoredSecurityConfiguration() {
    SettingsCache.invalidateSettings(AUTHENTICATION_CONFIGURATION.toString());
    SettingsCache.invalidateSettings(AUTHORIZER_CONFIGURATION.toString());
    try {
      SecurityConfigurationManager.getInstance().reloadIfStoredChanged();
    } catch (RuntimeException notApplied) {
      LOG.warn("Could not apply the security configuration another save stored", notApplied);
    }
  }

  @PATCH
  @Path("/security/config")
  @IdentityEndpoint
  @Operation(
      operationId = "patchSecurityConfig",
      summary = "Patch security configuration",
      description = "Update security configuration using JsonPatch with validation and reload",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patchSecurityConfig(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    authorizer.authorizeAdmin(securityContext);

    try {
      StoredSecurityConfiguration stored = systemRepository.getStoredSecurityConfiguration();
      SecurityConfiguration currentConfig = configurationOf(stored);

      // The patch works on the configuration as the admin reads it, so a copy or move from a secret
      // moves the mask; the secrets come back below where that is safe.
      SecurityConfiguration maskedConfig = maskedCopy(currentConfig);
      JsonPatch filteredPatch = systemRepository.filterInvalidPatchOperations(patch, maskedConfig);

      JsonValue patched = JsonUtils.applyPatch(maskedConfig, filteredPatch);
      String jsonString = patched.toString();
      SecurityConfiguration updatedConfig =
          JsonUtils.readValue(jsonString, SecurityConfiguration.class);
      preserveMaskedSecuritySecrets(updatedConfig, currentConfig);
      // A field the deployment owns cannot change whatever the validation would say about it.
      systemRepository.assertSecurityConfigurationWritable(updatedConfig);

      String currentUsername = SecurityUtil.getUserName(securityContext);
      SecurityValidationResponse validationResponse =
          systemRepository.validateSecurityConfigurationChange(
              currentConfig, updatedConfig, applicationConfig, currentUsername);

      boolean isValidConfig =
          validationResponse.getStatus() == SecurityValidationResponse.Status.SUCCESS;

      if (!isValidConfig) {
        // Consolidate all error messages for logging
        List<String> failedMessages = new ArrayList<>();
        if (validationResponse.getErrors() != null) {
          for (var error : validationResponse.getErrors()) {
            failedMessages.add(error.getField() + ": " + error.getError());
          }
        }

        // Log the errors
        if (!failedMessages.isEmpty()) {
          LOG.error(
              "Security configuration validation failed: {}", String.join("; ", failedMessages));
        }

        return Response.status(Response.Status.BAD_REQUEST).entity(validationResponse).build();
      }
      storeAndApply(updatedConfig, stored, currentConfig);
      return Response.noContent().build();
    } catch (PreconditionFailedException e) {
      // Another server, the CLI or an administration job changed the configuration since it was
      // read, or while this save was being applied.
      catchUpWithStoredSecurityConfiguration();
      throw e;
    } catch (WebApplicationException | SettingsManagedByEnvironmentException e) {
      throw e;
    } catch (Exception e) {
      LOG.error("Failed to patch security configuration", e);
      throw new RuntimeException("Failed to patch security configuration: " + e.getMessage());
    }
  }

  /** What is stored, falling back to this server's copy when the rows are missing. */
  private static SecurityConfiguration configurationOf(StoredSecurityConfiguration stored) {
    return stored == null
        ? JsonUtils.deepCopy(
            SecurityConfigurationManager.getInstance().getCurrentSecurityConfig(),
            SecurityConfiguration.class)
        : stored.configuration();
  }

  /**
   * Gives back the stored secrets a client sent masked or left out, but only while the setting each
   * one is used with is unchanged, so a write never sends a stored secret somewhere new. A secret
   * still masked after that has to be entered again
   * (ADR:2026-11-03-security-config-writes-never-move-a-stored-secret).
   */
  static void preserveMaskedSecuritySecrets(
      SecurityConfiguration updated, SecurityConfiguration original) {
    if (updated == null || updated.getAuthenticationConfiguration() == null) {
      return;
    }
    AuthenticationConfiguration originalAuthentication =
        original == null ? null : original.getAuthenticationConfiguration();
    SettingsSecrets.rejectForeignEncryptedSecrets(
        AUTHENTICATION_CONFIGURATION,
        updated.getAuthenticationConfiguration(),
        originalAuthentication);
    if (originalAuthentication != null) {
      TestLoginCandidates.restoreLiveSecretsInPlace(updated, original);
    }
    Set<String> withheld =
        SettingsSecrets.maskedSecrets(
            AUTHENTICATION_CONFIGURATION, updated.getAuthenticationConfiguration());
    if (!withheld.isEmpty()) {
      throw new BadRequestException(
          String.format(
              "Enter %s again: the setting it is used with changed.", String.join(", ", withheld)));
    }
  }

  @POST
  @Path("/security/validate")
  @Operation(
      operationId = "validateSecurityConfig",
      summary = "Validate security configuration",
      description = "Test the security configuration before applying it",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Security configuration validation results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SecurityValidationResponse.class)))
      })
  public SecurityValidationResponse validateSecurityConfig(
      @Context SecurityContext securityContext, SecurityConfiguration securityConfig) {
    authorizer.authorizeAdmin(securityContext);
    // Scope bean validation to the active provider, as the PUT does. This is the first call the SSO
    // form makes on save, so a cascade into an inactive provider's partially-filled block would
    // reject the request here, before the PUT is ever reached.
    validateConfigurationOfActiveProvider(securityConfig);
    String currentUsername = SecurityUtil.getUserName(securityContext);
    return systemRepository.validateSecurityConfiguration(
        withLiveSecretsRestored(securityConfig), applicationConfig, currentUsername);
  }

  @POST
  @Path("/security/test-login/validate-token")
  @Operation(
      operationId = "testLoginValidateToken",
      summary = "Validate an OIDC id_token against a candidate security configuration",
      description =
          "Admin-only. Validates a browser-obtained OIDC id_token against a candidate (unsaved) "
              + "security configuration and reports the identity, roles, teams and domain outcome a "
              + "real login would produce. Performs no side effects: no user is created, no token is "
              + "issued, and no session is started.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Test login result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestLoginResult.class)))
      })
  public TestLoginResult testLoginValidateToken(
      @Context SecurityContext securityContext, @Valid TestLoginTokenRequest request) {
    authorizer.authorizeAdmin(securityContext);
    return TestLoginService.resolveFromIdToken(
        request.getSecurityConfiguration(), request.getIdToken());
  }

  @POST
  @Path("/security/test-login/start")
  @Operation(
      operationId = "testLoginStart",
      summary = "Start an interactive Test Login against a candidate security configuration",
      description =
          "Admin-only. Starts a real sign-in round-trip against a candidate (unsaved) configuration "
              + "for providers whose live login runs on the server: confidential-client OIDC, SAML, "
              + "LDAP and Basic. Returns either an authorization URL to open in a popup or a request "
              + "for credentials; poll the result endpoint for the outcome. Never changes the live "
              + "configuration, creates a user, issues a token or starts a session.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Test login session",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestLoginSession.class))),
        @ApiResponse(
            responseCode = "400",
            description =
                "Invalid candidate, or a public-client OIDC provider (tested with validate-token)")
      })
  public TestLoginSession testLoginStart(
      @Context SecurityContext securityContext, TestLoginStartRequest request) {
    authorizer.authorizeAdmin(securityContext);
    SecurityConfiguration candidate = requireTestLoginCandidate(request);
    // Scope bean validation to the active provider, as the validate and PUT endpoints do.
    validateConfigurationOfActiveProvider(candidate);
    return TestLoginRoundTrip.getInstance()
        .start(SecurityUtil.getUserName(securityContext), withLiveSecretsRestored(candidate));
  }

  @GET
  @Path("/security/test-login/result/{testSessionId}")
  @Operation(
      operationId = "testLoginResult",
      summary = "Get the outcome of a Test Login",
      description =
          "Admin-only, and only for the admin who started the test. Returns the staged outcome of a "
              + "Test Login, or a pending timeline while the sign-in is still in progress.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Test login result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestLoginResult.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Unknown or expired test, or one started by another admin")
      })
  public TestLoginResult testLoginResult(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id returned when the test login was started")
          @PathParam("testSessionId")
          String testSessionId) {
    authorizer.authorizeAdmin(securityContext);
    return TestLoginRoundTrip.getInstance()
        .result(SecurityUtil.getUserName(securityContext), testSessionId);
  }

  @POST
  @Path("/security/test-login/credentials")
  @Operation(
      operationId = "testLoginCredentials",
      summary = "Complete an LDAP or Basic Test Login with credentials",
      description =
          "Admin-only, and only for the admin who started the test. Verifies the credentials "
              + "against the candidate configuration exactly as login would, without provisioning a "
              + "user, issuing a token, starting a session, or counting a failed attempt against the "
              + "account. Each test completes once, and attempts are rate-limited per admin.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Test login result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TestLoginResult.class))),
        @ApiResponse(responseCode = "400", description = "The test is not waiting for credentials"),
        @ApiResponse(responseCode = "404", description = "Unknown or expired test"),
        @ApiResponse(responseCode = "429", description = "Too many credential test logins")
      })
  public TestLoginResult testLoginCredentials(
      @Context SecurityContext securityContext, @Valid TestLoginCredentialsRequest request) {
    authorizer.authorizeAdmin(securityContext);
    return TestLoginRoundTrip.getInstance()
        .submitCredentials(SecurityUtil.getUserName(securityContext), request);
  }

  /**
   * The SSO form only ever holds the saved secrets masked, so its checks and its Test Login would
   * otherwise send the mask to the provider or directory and always fail.
   */
  private static SecurityConfiguration withLiveSecretsRestored(SecurityConfiguration candidate) {
    return TestLoginCandidates.withLiveSecretsRestored(
        candidate, SecurityConfigurationManager.getInstance().getCurrentSecurityConfig());
  }

  private static SecurityConfiguration requireTestLoginCandidate(TestLoginStartRequest request) {
    if (request == null || request.getSecurityConfiguration() == null) {
      throw new BadRequestException("A candidate securityConfiguration is required.");
    }
    return request.getSecurityConfiguration();
  }

  @GET
  @Path("/mcp/config")
  @Operation(
      operationId = "getMCPConfiguration",
      summary = "Get MCP server configuration",
      description =
          "Get the current MCP server configuration including base URL, allowed origins, and "
              + "timeout settings. The ETag header versions the general settings; send it on "
              + "If-Match when saving them.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "MCP configuration",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = MCPConfiguration.class))),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response getMCPConfiguration(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    McpConfigurationStore.Snapshot snapshot = McpConfigurationStore.create().readSnapshot();
    return snapshot.stored() == null
        ? Response.status(Response.Status.NOT_FOUND).entity("MCP configuration not found").build()
        : Response.ok(snapshot.stored())
            .header(
                HttpHeaders.ETAG, McpConfigurationVersion.toETag(snapshot.generalSettingsVersion()))
            .build();
  }

  @GET
  @Path("/mcp/tools")
  @Operation(
      operationId = "listMCPTools",
      summary = "List the MCP server's tools",
      description =
          "Names of the tools this MCP server registered at startup, including tools a "
              + "distribution adds and before read-only mode or disabled tools are applied. "
              + "The settings form offers these as the tools an admin can disable.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Tool names",
            content =
                @Content(
                    mediaType = "application/json",
                    array = @ArraySchema(schema = @Schema(type = "string")))),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public List<String> listMCPTools(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return McpToolRegistry.getToolNames();
  }

  @GET
  @Path("/mcp/tools/status")
  @Operation(
      operationId = "listMCPToolStatuses",
      summary = "List MCP tools and their effective availability",
      description =
          "Metadata, annotations, and effective availability of every registered MCP tool "
              + "evaluated against the latest persisted MCP configuration. The ETag header "
              + "versions the tool policy; send it on If-Match when saving the policy.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "MCP tool statuses",
            content =
                @Content(
                    mediaType = "application/json",
                    array = @ArraySchema(schema = @Schema(implementation = MCPToolStatus.class)))),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response getMCPToolStatuses(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    McpConfigurationStore.Snapshot snapshot = McpConfigurationStore.create().readSnapshot();
    return Response.ok(McpToolRegistry.getToolStatuses(snapshot.current()))
        .header(HttpHeaders.ETAG, McpConfigurationVersion.toETag(snapshot.toolPolicyVersion()))
        .build();
  }

  /** Kept for existing Java callers; REST clients get the policy version from {@link #getMCPToolStatuses}. */
  public List<MCPToolStatus> listMCPToolStatuses(SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    return McpToolRegistry.getToolStatuses(McpConfigurationStore.create().readSnapshot().current());
  }

  @GET
  @Path("/mcp/tools/policy")
  @Operation(
      operationId = "getMCPToolPolicy",
      summary = "Get the effective MCP tool policy",
      description =
          "The effective read-only mode and disabled tool names, including deployment defaults "
              + "when no MCP configuration is stored yet. The ETag header versions the tool policy; "
              + "send it on If-Match when saving the policy.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Effective MCP tool policy",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = MCPToolPolicy.class))),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response getMCPToolPolicy(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);
    final McpConfigurationStore.Snapshot snapshot = McpConfigurationStore.create().readSnapshot();
    return Response.ok(snapshot.toolPolicy())
        .header(HttpHeaders.ETAG, McpConfigurationVersion.toETag(snapshot.toolPolicyVersion()))
        .build();
  }

  @PUT
  @Path("/mcp/tools/policy")
  @Operation(
      operationId = "updateMCPToolPolicy",
      summary = "Update MCP tool availability controls",
      description =
          "Atomically updates MCP read-only mode and, when present, disabled tool names while "
              + "preserving concurrent general MCP configuration edits. Send the ETag from GET "
              + "/system/mcp/tools/status on If-Match to reject a save based on a stale policy.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Updated MCP tool policy",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = MCPToolPolicy.class))),
        @ApiResponse(responseCode = "400", description = "Missing or invalid tool policy"),
        @ApiResponse(responseCode = "403", description = "Forbidden"),
        @ApiResponse(responseCode = "409", description = "Setting managed by deployment"),
        @ApiResponse(
            responseCode = "412",
            description = "MCP tool policy changed since If-Match was read, or concurrently")
      })
  public Response updateMCPToolPolicy(
      @Context SecurityContext securityContext,
      @Parameter(description = "Tool-policy ETag from GET /system/mcp/tools/status")
          @HeaderParam(HttpHeaders.IF_MATCH)
          String ifMatch,
      @RequestBody(
              description = "readOnly is required; an omitted disabledTools keeps the stored list",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = MCPToolPolicy.class)))
          JsonNode requestBody) {
    authorizer.authorizeAdmin(securityContext);
    final MCPToolPolicy saved =
        saveToolPolicy(
            securityContext,
            McpConfigurationStore.parseToolPolicy(requestBody),
            McpConfigurationVersion.fromIfMatch(ifMatch));
    return Response.ok(saved)
        .header(
            HttpHeaders.ETAG,
            McpConfigurationVersion.toETag(McpConfigurationVersion.ofToolPolicy(saved)))
        .build();
  }

  /** Kept for existing Java callers: replaces both fields, without an {@code If-Match} precondition. */
  public MCPToolPolicy updateMCPToolPolicy(
      SecurityContext securityContext, MCPToolPolicy toolPolicy) {
    authorizer.authorizeAdmin(securityContext);
    if (toolPolicy == null) {
      throw new BadRequestException("MCP tool policy must not be null.");
    }
    return saveToolPolicy(securityContext, toolPolicy, null);
  }

  private MCPToolPolicy saveToolPolicy(
      final SecurityContext securityContext,
      final MCPToolPolicy toolPolicy,
      final String expectedVersion) {
    final MCPToolPolicy saved =
        McpConfigurationStore.create()
            .updateToolPolicy(
                toolPolicy, expectedVersion, SecurityUtil.getUserName(securityContext));
    SecurityConfigurationManager.getInstance().reloadSecuritySystem();
    return saved;
  }

  /**
   * Java callers' full replace: every field of {@code mcpConfig}, generated defaults included,
   * overwrites the stored value, so an unset {@code readOnly}, {@code disabledTools} or {@code
   * offeredTools} resets it. REST clients that omit fields go through {@link
   * #updateMCPConfigurationPayload}, which keeps them.
   */
  public Response updateMCPConfiguration(
      SecurityContext securityContext, MCPConfiguration mcpConfig) {
    return updateMCPConfigurationPayload(
        securityContext, null, mcpConfig == null ? null : JsonUtils.valueToTree(mcpConfig));
  }

  /** Kept for existing Java callers: saves without an {@code If-Match} precondition. */
  public Response updateMCPConfigurationPayload(
      SecurityContext securityContext, JsonNode requestBody) {
    return updateMCPConfigurationPayload(securityContext, null, requestBody);
  }

  @PUT
  @Path("/mcp/config")
  @Operation(
      operationId = "updateMCPConfiguration",
      summary = "Update MCP server configuration",
      description =
          "Update MCP server configuration. Changes take effect after server reload. "
              + "Note: Updating MCP configuration will reload the security system to apply changes.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "MCP configuration updated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = MCPConfiguration.class))),
        @ApiResponse(responseCode = "400", description = "Invalid configuration"),
        @ApiResponse(responseCode = "403", description = "Forbidden"),
        @ApiResponse(responseCode = "409", description = "Setting managed by deployment"),
        @ApiResponse(
            responseCode = "412",
            description = "MCP settings changed since If-Match was read, or concurrently")
      })
  public Response updateMCPConfigurationPayload(
      @Context SecurityContext securityContext,
      @Parameter(description = "General-settings ETag from GET /system/mcp/config")
          @HeaderParam(HttpHeaders.IF_MATCH)
          String ifMatch,
      @RequestBody(
              description = "MCP server configuration",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = MCPConfiguration.class)))
          JsonNode requestBody) {
    authorizer.authorizeAdmin(securityContext);
    if (requestBody == null || !requestBody.isObject()) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("MCP configuration payload must be a JSON object")
          .build();
    }

    try {
      MCPConfiguration mcpConfig = JsonUtils.convertValue(requestBody, MCPConfiguration.class);
      MCPConfiguration savedConfig =
          McpConfigurationStore.create()
              .updateConfiguration(
                  requestBody,
                  mcpConfig,
                  McpConfigurationVersion.fromIfMatch(ifMatch),
                  SecurityUtil.getUserName(securityContext));
      SecurityConfigurationManager.getInstance().reloadSecuritySystem();
      return Response.ok(savedConfig)
          .header(
              HttpHeaders.ETAG,
              McpConfigurationVersion.toETag(
                  McpConfigurationVersion.ofGeneralSettings(savedConfig)))
          .build();
    } catch (BadRequestException
        | SettingsManagedByEnvironmentException
        | PreconditionFailedException e) {
      throw e;
    } catch (IllegalArgumentException e) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("Invalid MCP configuration: " + e.getMessage())
          .build();
    } catch (Exception e) {
      LOG.error("Failed to update MCP configuration", e);
      return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
          .entity("Failed to update MCP configuration. Please check server logs for details.")
          .build();
    }
  }

  private static MCPConfiguration toMcpConfiguration(JsonNode configNode) {
    try {
      return JsonUtils.convertValue(configNode, MCPConfiguration.class);
    } catch (IllegalArgumentException e) {
      throw new BadRequestException("Invalid MCP configuration: " + e.getMessage(), e);
    }
  }

  private Response mcpSettingsResponse(MCPConfiguration saved) {
    return forResponse(
        new RestUtil.PutResponse<>(
                Response.Status.OK,
                new Settings().withConfigType(MCP_CONFIGURATION).withConfigValue(saved),
                EventType.ENTITY_UPDATED)
            .toResponse());
  }

  @GET
  @Path("/cache/stats")
  @Operation(
      operationId = "getCacheStats",
      summary = "Get cache statistics",
      description = "Get cache statistics including hit rates and sizes",
      responses = {
        @ApiResponse(responseCode = "200", description = "Cache statistics"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response getCacheStats(@Context SecurityContext securityContext) {
    authorizer.authorizeAdmin(securityContext);

    CacheProvider cacheProvider = CacheBundle.getCacheProvider();
    Map<String, Object> stats = cacheProvider.getStats();
    // Gate on the *configured* provider, not the runtime available() flag. When the cache
    // is configured but temporarily unavailable (circuit breaker tripped, init failed,
    // Redis restarting) the app-level CacheMetrics counters are still meaningful for
    // diagnosing the outage — that's exactly when an operator wants to inspect them.
    // We only suppress the metrics block when CACHE_PROVIDER=none because the metrics
    // singleton is never initialized in that mode and CacheMetrics.getInstance() would
    // log a WARN on every poll.
    CacheConfig cacheConfig = CacheBundle.getCacheConfig();
    boolean cacheConfigured =
        cacheConfig != null && cacheConfig.provider != CacheConfig.Provider.none;
    if (cacheConfigured) {
      CacheMetrics metrics = CacheMetrics.getInstance();
      if (metrics != null) {
        stats.put("metrics", metrics.snapshot());
      }
    }
    return Response.ok(stats).build();
  }

  // Minimum literal prefix required on cache patterns before the first wildcard. Stops a
  // careless or malicious admin from issuing `*` / `om:*` (broad scans/deletes that can
  // block the Redis cluster on a large keyspace). Tuned to require at least `om:<env>:<layer>:`
  // worth of literal context — i.e. ~6 characters before any wildcard.
  private static final int CACHE_PATTERN_MIN_LITERAL_PREFIX = 6;

  // Disallow patterns that are pure wildcards or have a tiny literal prefix. ReDoS-safe:
  // single linear scan; no backtracking.
  private static String validateCachePattern(String pattern) {
    if (pattern == null || pattern.isBlank()) {
      return "pattern query param required";
    }
    int firstWildcard = -1;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c == '*' || c == '?' || c == '[') {
        firstWildcard = i;
        break;
      }
    }
    int literalPrefixLen = firstWildcard < 0 ? pattern.length() : firstWildcard;
    if (literalPrefixLen < CACHE_PATTERN_MIN_LITERAL_PREFIX) {
      return "pattern must have at least "
          + CACHE_PATTERN_MIN_LITERAL_PREFIX
          + " literal characters before any wildcard (got "
          + literalPrefixLen
          + ")";
    }
    return null;
  }

  @GET
  @Path("/cache/keys")
  @Operation(
      operationId = "scanCacheKeys",
      summary = "SCAN keys matching a pattern (admin)",
      description =
          "Issues a Redis SCAN with the given glob-style pattern (e.g.,"
              + " 'om:prod:e:table:*') and returns the total match count. The"
              + " pattern must have at least 6 literal characters before any"
              + " wildcard (enforced by validateCachePattern) so unbounded scans"
              + " like '*' or 'om:*' are rejected. Returns -1 count if the cache"
              + " provider doesn't support SCAN (Noop).",
      responses = {
        @ApiResponse(responseCode = "200", description = "Match count"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response scanCacheKeys(
      @Context SecurityContext securityContext, @QueryParam("pattern") String pattern) {
    authorizer.authorizeAdmin(securityContext);
    String invalid = validateCachePattern(pattern);
    if (invalid != null) {
      return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", invalid)).build();
    }
    long count = CacheBundle.getCacheProvider().scanCount(pattern);
    return Response.ok(Map.of("pattern", pattern, "count", count)).build();
  }

  @POST
  @Path("/cache/invalidate")
  @Operation(
      operationId = "invalidateCacheByPattern",
      summary = "Invalidate cache keys matching a pattern (admin)",
      description =
          "Issues a Redis SCAN+UNLINK against the supplied pattern. Use sparingly and with a"
              + " precise pattern; broad globs (e.g., 'om:prod:*') block the cluster on a"
              + " large keyspace. Returns the number of keys deleted, or 0 if the provider"
              + " doesn't support pattern deletion (Noop).",
      responses = {
        @ApiResponse(responseCode = "200", description = "Number of keys deleted"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response invalidateCacheByPattern(
      @Context SecurityContext securityContext, @QueryParam("pattern") String pattern) {
    authorizer.authorizeAdmin(securityContext);
    String invalid = validateCachePattern(pattern);
    if (invalid != null) {
      return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", invalid)).build();
    }
    long deleted = CacheBundle.getCacheProvider().scanDelete(pattern);
    return Response.ok(Map.of("pattern", pattern, "deleted", deleted)).build();
  }

  @POST
  @Path("/cache/invalidate/entity")
  @Operation(
      operationId = "invalidateCacheForEntity",
      summary = "Invalidate every cache layer for a single entity (admin)",
      description =
          "Fans an invalidation out to every registered Invalidatable cache layer (lineage,"
              + " not-found, future layers). Use type+id, or type+fqn, or both. Effective on"
              + " all pods via the existing pub-sub channel.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Invalidated"),
        @ApiResponse(responseCode = "403", description = "Forbidden")
      })
  public Response invalidateCacheForEntity(
      @Context SecurityContext securityContext,
      @QueryParam("type") String type,
      @QueryParam("id") String idStr,
      @QueryParam("fqn") String fqn) {
    authorizer.authorizeAdmin(securityContext);
    // Normalize empty/whitespace query params to null up front so a request like
    // `?type=X&id=&fqn=` doesn't slip past the required-params check on a non-null but
    // blank `id` and then fall through to "neither id nor fqn was actually supplied".
    String normalizedIdStr = (idStr == null || idStr.isBlank()) ? null : idStr;
    String normalizedFqn = (fqn == null || fqn.isBlank()) ? null : fqn;
    if (type == null || type.isBlank() || (normalizedIdStr == null && normalizedFqn == null)) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(Map.of("error", "type and one of (id, fqn) are required"))
          .build();
    }
    UUID id = null;
    if (normalizedIdStr != null) {
      try {
        id = UUID.fromString(normalizedIdStr);
      } catch (IllegalArgumentException e) {
        return Response.status(Response.Status.BAD_REQUEST)
            .entity(Map.of("error", "id is not a valid UUID"))
            .build();
      }
    }
    // If the caller only supplied fqn, resolve to id so id-keyed cache layers (CachedLineage,
    // CACHE_WITH_ID, NotFoundCache id-side) can be invalidated too. Without this resolution
    // the endpoint silently misses those layers and the "invalidate every cache layer for this
    // entity" contract isn't met.
    //
    // Use fromCache=false: this is an admin force-invalidate path, so any stale signal from
    // L1, NotFoundCache, or the Redis L2 entity cache must not short-circuit the resolution.
    // The whole point of the endpoint is to recover from a poisoned cache state — going
    // straight to the DB guarantees we'll find the entity if it actually exists, even when
    // NotFoundCache mistakenly says it doesn't.
    //
    // Lookup failures (entity truly missing, FQN typo) are logged at DEBUG; the request still
    // proceeds with fqn-only invalidation. fqn-keyed layers benefit and an "invalidate
    // something that's gone" is harmless for the id-keyed layers.
    if (id == null && normalizedFqn != null) {
      try {
        EntityRepository<?> repository = Entity.getEntityRepository(type);
        EntityInterface<?> resolved = repository.findByName(normalizedFqn, Include.ALL, false);
        if (resolved != null) {
          id = resolved.getId();
        }
      } catch (Exception lookupFailure) {
        LOG.debug(
            "Could not resolve id for type={} fqn={} during cache invalidation; "
                + "proceeding with fqn-only invalidation",
            type,
            normalizedFqn,
            lookupFailure);
      }
    }
    // Reach every cache layer that holds entries keyed by this entity:
    //   1. INVALIDATABLES registry (lineage cache, not-found cache, future Redis-backed layers)
    //      via CacheBundle.invalidateEntity.
    //   2. Guava L1 caches (CACHE_WITH_ID, CACHE_WITH_NAME) — the hot path on every entity
    //      GET; without explicit eviction here, an admin force-invalidate wouldn't actually
    //      take effect on the originating pod's in-memory cache. The static
    //      EntityRepository.invalidateCacheForEntity also propagates over the pub-sub channel
    //      to other pods so multi-replica deploys all evict simultaneously.
    CacheBundle.invalidateEntity(type, id, normalizedFqn);
    EntityRepository.invalidateCacheForEntity(type, id, normalizedFqn);
    return Response.ok(Map.of("invalidated", true, "type", type)).build();
  }

  private void validateGlossaryTermRelationSettingsUpdate(Settings newSettings) {
    Settings currentSettings =
        systemRepository.getConfigWithKey(GLOSSARY_TERM_RELATION_SETTINGS.value());
    if (currentSettings == null) {
      return;
    }

    GlossaryTermRelationSettings currentConfig =
        JsonUtils.convertValue(
            currentSettings.getConfigValue(), GlossaryTermRelationSettings.class);
    GlossaryTermRelationSettings newConfig =
        JsonUtils.convertValue(newSettings.getConfigValue(), GlossaryTermRelationSettings.class);

    GlossaryTermRelationSettingsUtil.validateSystemDefinedRelationTypesPreserved(
        currentConfig, newConfig);
    if (currentConfig == null
        || newConfig == null
        || currentConfig.getRelationTypes() == null
        || newConfig.getRelationTypes() == null) {
      return;
    }

    List<String> currentRelationTypeNames =
        currentConfig.getRelationTypes().stream().map(GlossaryTermRelationType::getName).toList();
    List<String> newRelationTypeNames =
        newConfig.getRelationTypes().stream().map(GlossaryTermRelationType::getName).toList();

    List<String> removedRelationTypes =
        currentRelationTypeNames.stream()
            .filter(name -> !newRelationTypeNames.contains(name))
            .toList();

    if (removedRelationTypes.isEmpty()) {
      return;
    }

    GlossaryTermRepository glossaryTermRepository =
        (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM);
    List<RelationshipTypeUsage> usageCounts = glossaryTermRepository.getRelationTypeUsageCounts();

    List<String> inUseRelationTypes =
        removedRelationTypes.stream()
            .filter(name -> relationTypeUsage(name, usageCounts) > 0)
            .toList();

    if (!inUseRelationTypes.isEmpty()) {
      StringBuilder message = new StringBuilder("Cannot delete relation types that are in use: ");
      for (String relationTypeName : inUseRelationTypes) {
        int count = relationTypeUsage(relationTypeName, usageCounts);
        message.append(
            String.format("%s (%d usage%s), ", relationTypeName, count, count == 1 ? "" : "s"));
      }
      message.setLength(message.length() - 2);
      throw new SystemSettingsException(message.toString());
    }
    // The setting is saved before its types are deleted, so a delete the guard would refuse has to
    // be refused here, while nothing is written yet.
    ((RelationshipTypeRepository) Entity.getEntityRepository(Entity.RELATIONSHIP_TYPE))
        .requireRemovableTogether(
            removedRelationTypes,
            new LegacyRelationshipTypeMapper(Clock.systemUTC())
                .map(newConfig, Entity.ADMIN_USER_NAME));
  }

  private static int relationTypeUsage(
      String relationTypeName, List<RelationshipTypeUsage> usageCounts) {
    return usageCounts.stream()
        .filter(usage -> relationTypeName.equals(usage.getRelationshipType().getName()))
        .mapToInt(RelationshipTypeUsage::getCount)
        .findFirst()
        .orElse(0);
  }

  private void validateSparqlQuerySettings(SparqlQuerySettings settings) {
    if (settings == null || settings.getQueryTemplates() == null) {
      throw new SystemSettingsException("SPARQL query templates are required");
    }
    if (settings.getQueryTemplates().size() > 50) {
      throw new SystemSettingsException("At most 50 SPARQL query templates are allowed");
    }

    Set<UUID> queryIds = new HashSet<>();
    for (SavedSparqlQuery query : settings.getQueryTemplates()) {
      if (query == null || query.getId() == null || !queryIds.add(query.getId())) {
        throw new SystemSettingsException("SPARQL query template IDs must be present and unique");
      }
      String name = query.getName() == null ? "" : query.getName().trim();
      if (name.isEmpty() || name.length() > 256) {
        throw new SystemSettingsException(
            "SPARQL query template names must contain 1 to 256 characters");
      }
      String queryBody = query.getQuery() == null ? "" : query.getQuery().trim();
      if (queryBody.isEmpty() || queryBody.length() > 100000) {
        throw new SystemSettingsException(
            "SPARQL query template bodies must contain 1 to 100000 characters");
      }
      if (query.getFormat() == null
          || query.getInference() == null
          || query.getSavedAt() == null
          || query.getSavedAt() < 0) {
        throw new SystemSettingsException("SPARQL query template metadata is incomplete");
      }
      query.setName(name);
    }
  }

  private void normalizeGlossaryTermRelationSettings(GlossaryTermRelationSettings settings) {
    GlossaryTermRelationSettingsUtil.normalize(settings);
  }

  private boolean isUserReadableSetting(String name) {
    return USER_READABLE_SETTINGS.contains(name.toLowerCase(Locale.ROOT));
  }

  private GlossaryTermRelationSettings getGlossaryTermRelationSettings() {
    Settings settings = systemRepository.getConfigWithKey(GLOSSARY_TERM_RELATION_SETTINGS.value());
    if (settings == null || settings.getConfigValue() == null) {
      throw new NotFoundException("Glossary term relation settings were not found.");
    }

    return JsonUtils.convertValue(settings.getConfigValue(), GlossaryTermRelationSettings.class);
  }

  private int findRelationTypeIndex(GlossaryTermRelationSettings settings, String name) {
    List<GlossaryTermRelationType> relationTypes = settings.getRelationTypes();
    if (relationTypes != null) {
      for (int index = 0; index < relationTypes.size(); index++) {
        GlossaryTermRelationType relationType = relationTypes.get(index);
        if (relationType != null && name.equals(relationType.getName())) {
          return index;
        }
      }
    }
    throw new NotFoundException(String.format("Relation type '%s' was not found.", name));
  }

  private record LegacyRelationshipTypeUpdate(
      GlossaryTermRelationSettings previous, GlossaryTermRelationSettings updated) {}
}
