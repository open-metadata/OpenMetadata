package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.SYSTEM_PROFILE_EXTENSION;
import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.TABLE_COLUMN_PROFILE_EXTENSION;
import static org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO.TABLE_PROFILE_EXTENSION;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.CreateEntityProfile;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.EntityProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.entityProfiles.EntityProfileMapper;
import org.openmetadata.service.resources.entityProfiles.EntityProfileResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.RestUtil;

public class EntityProfileRepository extends EntityTimeSeriesRepository<EntityProfile> {
  public static final EntityProfileMapper entityProfileMapper = new EntityProfileMapper();

  public EntityProfileRepository() {
    super(
        EntityProfileResource.COLLECTION_PATH,
        Entity.getCollectionDAO().profilerDataTimeSeriesDao(),
        EntityProfile.class,
        Entity.ENTITY_PROFILE);
  }

  public ResultList<EntityProfile> listProfileData(
      ListFilter filter,
      Long startTs,
      Long endTs,
      Boolean authorizePII,
      Authorizer authorizer,
      SecurityContext securityContext) {
    List<EntityProfile> entityProfileList;
    entityProfileList =
        JsonUtils.readObjects(
            ((TimeSeriesDAOs.ProfilerDataTimeSeriesDAO) timeSeriesDao)
                .listEntityProfileData(filter, startTs, endTs),
            EntityProfile.class);

    entityProfileList =
        entityProfileList.stream().map(EntityProfileRepository::deserializeProfileData).toList();

    if (!authorizePII) {
      entityProfileList = maskEntityProfiles(entityProfileList);
    }
    maskCategoryValues(entityProfileList, authorizer, securityContext);
    return new ResultList<>(
        entityProfileList, startTs.toString(), endTs.toString(), entityProfileList.size());
  }

  private static void maskCategoryValues(
      List<EntityProfile> entityProfiles, Authorizer authorizer, SecurityContext securityContext) {
    List<EntityProfile> categoricalProfiles =
        entityProfiles.stream()
            .filter(
                profile -> profile.getProfileType() == CreateEntityProfile.ProfileTypeEnum.COLUMN)
            .filter(profile -> hasCategoryValues((ColumnProfile) profile.getProfileData()))
            .toList();
    if (!categoricalProfiles.isEmpty()) {
      TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
      List<Table> tables = categoryTables(repository, categoricalProfiles);
      Map<UUID, Predicate<String>> masks =
          categoryMasks(repository, tables, authorizer, securityContext);
      for (EntityProfile profile : categoricalProfiles) {
        maskCategoryValues(
            (ColumnProfile) profile.getProfileData(), masks.get(profileTableId(profile)));
      }
    }
  }

  private static UUID profileTableId(EntityProfile profile) {
    EntityReference reference = profile.getEntityReference();
    return reference != null && Entity.TABLE.equals(reference.getType()) ? reference.getId() : null;
  }

  private static List<Table> categoryTables(
      TableRepository repository, List<EntityProfile> profiles) {
    List<UUID> ids =
        profiles.stream()
            .map(EntityProfileRepository::profileTableId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    return ids.isEmpty()
        ? List.of()
        : repository.get(null, ids, categoryAccessFields(repository), Include.ALL);
  }

  static void maskCategoryValues(
      String tableFqn,
      List<ColumnProfile> profiles,
      Authorizer authorizer,
      SecurityContext securityContext) {
    if (profiles.stream().anyMatch(EntityProfileRepository::hasCategoryValues)) {
      TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
      Table table =
          repository.getByName(null, tableFqn, categoryAccessFields(repository), Include.ALL, true);
      Predicate<String> mask =
          categoryMasks(repository, List.of(table), authorizer, securityContext).get(table.getId());
      profiles.forEach(profile -> maskCategoryValues(profile, mask));
    }
  }

  private static Fields categoryAccessFields(TableRepository repository) {
    return ResourceContext.authorizationFields(
        repository, repository.getFields(Set.of(Entity.FIELD_TAGS, Entity.FIELD_COLUMNS)));
  }

  private static Map<UUID, Predicate<String>> categoryMasks(
      TableRepository repository,
      List<Table> tables,
      Authorizer authorizer,
      SecurityContext securityContext) {
    return new ViewPermissionFilter(authorizer)
            .retainPermitted(
                securityContext,
                Entity.TABLE,
                repository,
                tables,
                List.of(MetadataOperation.VIEW_SAMPLE_DATA))
            .stream()
            .collect(
                Collectors.toMap(
                    Table::getId,
                    table ->
                        authorizer.authorizePII(securityContext, table.getOwners())
                            ? name -> false
                            : maskedProfileColumns(table)));
  }

  private static Predicate<String> maskedProfileColumns(Table table) {
    final Predicate<String> maskedSample = PIIMasker.maskedSampleColumns(table);
    return name -> {
      // A dotted profile can name both a literal column and a field inside a sampled cell.
      boolean masked = name == null || maskedSample.test(name);
      if (!masked && name.contains(Entity.SEPARATOR)) {
        final List<Column> path = ColumnUtil.resolveColumnChainByPath(table.getColumns(), name);
        masked = path.isEmpty() || maskedSample.test(path.getFirst().getName());
      }
      return masked;
    };
  }

  private static boolean hasCategoryValues(ColumnProfile profile) {
    return profile != null
        && profile.getCardinalityDistribution() != null
        && profile.getCardinalityDistribution().getCategories() != null
        && !profile.getCardinalityDistribution().getCategories().isEmpty();
  }

  private static void maskCategoryValues(ColumnProfile profile, Predicate<String> mask) {
    if (hasCategoryValues(profile) && (mask == null || mask.test(profile.getName()))) {
      profile.getCardinalityDistribution().setCategories(null);
    }
  }

  public Response addProfileData(
      UriInfo uriInfo, EntityInterface<?> entity, CreateEntityProfile createEntityProfile) {
    RestUtil.validateTimestampMilliseconds(createEntityProfile.getTimestamp());

    EntityProfile entityProfile =
        entityProfileMapper
            .createToEntity(createEntityProfile, null)
            .withEntityReference(entity.getEntityReference());
    String jsonSchema = getJsonSchema(entityProfile.getProfileType());
    String extension = getExtension(entityProfile.getProfileType());

    if (entityProfile.getProfileType().equals(CreateEntityProfile.ProfileTypeEnum.SYSTEM)) {
      insertSystemProfile(entity, extension, entityProfile);
    } else {
      String fqn;
      if (entityProfile.getProfileType().equals(CreateEntityProfile.ProfileTypeEnum.COLUMN)) {
        // we need to store column profile against the column FQN
        ColumnProfile columnProfile =
            (ColumnProfile) deserializeProfileData(entityProfile).getProfileData();
        Column column = EntityUtil.getColumn((Table) entity, columnProfile.getName());
        fqn = column.getFullyQualifiedName();
      } else {
        fqn = entity.getFullyQualifiedName();
      }
      timeSeriesDao.insert(fqn, extension, jsonSchema, JsonUtils.pojoToJson(entityProfile));
      // Profiles are time-series rows that no entity hook sees; the graph carries the latest one.
      RdfUpdater.updateEntity(entity);
    }
    return Response.created(uriInfo.getRequestUri()).entity(entityProfile).build();
  }

  public void deleteEntityProfile(
      String entityType, String entityFqn, ListFilter filter, Long timestamp) {
    ((TimeSeriesDAOs.ProfilerDataTimeSeriesDAO) timeSeriesDao)
        .deleteEntityProfileData(filter, timestamp);
    refreshProfiledEntity(entityType, entityFqn);
  }

  /** A deleted profile may have been the latest one, which the graph then has to replace. */
  private static void refreshProfiledEntity(String entityType, String entityFqn) {
    if (RdfUpdater.isEnabled()) {
      Optional.ofNullable(
              Entity.getEntityRepository(entityType)
                  .findByNameOrNull(entityFqn, Include.NON_DELETED))
          .ifPresent(RdfUpdater::updateEntity);
    }
  }

  private void insertSystemProfile(
      EntityInterface<?> entity, String extension, EntityProfile entityProfile) {
    // For system profile, timestamp corresponds to the operation time not the profiling time
    // We need to first check if there is an existing system profile at the same timestamp
    // If yes, we update the existing record
    // If no, we insert a new record
    SystemProfile systemProfile =
        (SystemProfile) deserializeProfileData(entityProfile).getProfileData();
    TimeSeriesDAOs.ProfilerDataTimeSeriesDAO profilerDao =
        (TimeSeriesDAOs.ProfilerDataTimeSeriesDAO) timeSeriesDao;
    String storedSystemProfile =
        profilerDao.getSystemProfileAtTimestamp(
            entity.getFullyQualifiedName(),
            extension,
            systemProfile.getTimestamp(),
            systemProfile.getOperation().value());
    profilerDao.storeSystemProfile(
        entity.getFullyQualifiedName(),
        SYSTEM_PROFILE_EXTENSION,
        "systemProfile",
        JsonUtils.pojoToJson(entityProfile),
        systemProfile.getTimestamp(),
        systemProfile.getOperation().value(),
        storedSystemProfile != null);
  }

  public static String getExtension(CreateEntityProfile.ProfileTypeEnum profileTypeEnum) {
    return switch (profileTypeEnum) {
      case CreateEntityProfile.ProfileTypeEnum.TABLE -> TABLE_PROFILE_EXTENSION;
      case CreateEntityProfile.ProfileTypeEnum.COLUMN -> TABLE_COLUMN_PROFILE_EXTENSION;
      case CreateEntityProfile.ProfileTypeEnum.SYSTEM -> SYSTEM_PROFILE_EXTENSION;
    };
  }

  private String getJsonSchema(CreateEntityProfile.ProfileTypeEnum profileTypeEnum) {
    return switch (profileTypeEnum) {
      case CreateEntityProfile.ProfileTypeEnum.TABLE -> "tableProfile";
      case CreateEntityProfile.ProfileTypeEnum.COLUMN -> "columnProfile";
      case CreateEntityProfile.ProfileTypeEnum.SYSTEM -> "systemProfile";
    };
  }

  private List<EntityProfile> maskEntityProfiles(List<EntityProfile> entityProfiles) {
    return entityProfiles.stream().map(this::maskEntityProfile).toList();
  }

  private EntityProfile maskEntityProfile(EntityProfile entityProfile) {
    return switch (entityProfile.getProfileType()) {
      case COLUMN -> {
        String entityFqn = entityProfile.getEntityReference().getFullyQualifiedName();
        ColumnProfile columnProfile =
            PIIMasker.maskColumnProfile(entityFqn, (ColumnProfile) entityProfile.getProfileData());
        yield entityProfile.withProfileData(columnProfile);
      }
      case TABLE, SYSTEM -> entityProfile;
    };
  }

  public static EntityProfile deserializeProfileData(EntityProfile entityProfile) {
    Object profileData = entityProfile.getProfileData();

    // If profileData is a LinkedHashMap, convert it to the proper type based on profileType
    if (profileData instanceof Map<?, ?> map) {
      try {
        String jsonString = JsonUtils.pojoToJson(map);
        Object convertedProfileData =
            switch (entityProfile.getProfileType()) {
              case TABLE -> JsonUtils.readValue(jsonString, TableProfile.class);
              case COLUMN -> JsonUtils.readValue(jsonString, ColumnProfile.class);
              case SYSTEM -> JsonUtils.readValue(jsonString, SystemProfile.class);
            };
        return entityProfile.withProfileData(convertedProfileData);
      } catch (Exception e) {
        // If conversion fails, return the original entity
        return entityProfile;
      }
    }

    return entityProfile;
  }
}
