package org.openmetadata.service.search;

import static org.openmetadata.service.exception.CatalogExceptionMessage.NOT_IMPLEMENTED_METHOD;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipRequest;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.exception.CustomExceptionMessage;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.queries.SearchQueryDsl;
import org.openmetadata.service.search.security.NonNestedOwnerIndexes;
import org.openmetadata.service.search.security.RBACConditionEvaluator;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.util.PerRequestContextCleaner;

public interface SearchClient
    extends IndexManagementClient,
        EntityManagementClient,
        GenericClient,
        DataInsightAggregatorClient,
        SearchManagementClient {
  String UPSTREAM_LINEAGE_FIELD = "upstreamLineage";
  String UPSTREAM_ENTITY_RELATIONSHIP_FIELD = "upstreamEntityRelationship";
  String FQN_FIELD = "fullyQualifiedName";
  ExecutorService asyncExecutor = Executors.newFixedThreadPool(1);
  String UPDATE = "update";

  String ADD = "add";

  String DELETE = "delete";
  String GLOBAL_SEARCH_ALIAS = "all";
  String DATA_ASSET_SEARCH_ALIAS = "dataAsset";
  String GLOSSARY_TERM_SEARCH_INDEX = "glossary_term_search_index";
  String RELATIONSHIP_TYPE_SEARCH_INDEX = "relationship_type_search_index";
  String TABLE_SEARCH_INDEX = "table_search_index";
  String TAG_SEARCH_INDEX = "tag_search_index";
  String DEFAULT_UPDATE_SCRIPT =
      """
      for (k in params.keySet()) {
        if (k != 'fieldsToRemove') {
          ctx._source.put(k, params.get(k))
        }
      }
      if (params.containsKey('fieldsToRemove')) {
        for (field in params.fieldsToRemove) {
          ctx._source.remove(field)
        }
      }
      """;
  String REMOVE_DOMAINS_CHILDREN_SCRIPT =
      "ctx._source.domains.removeIf(domain -> domain.id == params.id)";

  // Updates field if null or if inherited is true and the parent is the same (matched by previous
  // ID), setting inherited=true on the new object.
  String PROPAGATE_ENTITY_REFERENCE_FIELD_SCRIPT =
      """
      if (ctx._source.%s == null || (ctx._source.%s != null && ctx._source.%s.inherited == true)) {
        def newObject = params.%s;
        newObject.inherited = true;
        ctx._source.put('%s', newObject);
      }
      """;

  String PROPAGATE_FIELD_SCRIPT = "ctx._source.put('%s', params.%s);";

  String PROPAGATE_NESTED_FIELD_SCRIPT = "ctx._source.%s = params.%s;";

  String REMOVE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT =
      "if ((ctx._source.%s != null) && (ctx._source.%s.inherited == true)){ ctx._source.remove('%s');}";
  String REMOVE_PROPAGATED_FIELD_SCRIPT = "ctx._source.remove('%s');";

  // Updates field if inherited is true and the parent is the same (matched by previous ID), setting
  // inherited=true on the new object.
  String UPDATE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT =
      """
      if (ctx._source.%s == null || (ctx._source.%s.inherited == true && ctx._source.%s.id == params.entityBeforeUpdate.id)) {
        def newObject = params.%s;
        newObject.inherited = true;
        ctx._source.put('%s', newObject);
      }
      """;

  /**
   * Painless snippet that re-derives {@code tier} / {@code classificationTags} /
   * {@code glossaryTags} from the current state of {@code ctx._source.tags}. Append this to every
   * script that mutates {@code tags[]} so live-indexing updates produce the same separation that
   * {@code TaggableIndex.applyTagFields} (the reindex path) produces. Without this, a propagation
   * or glossary-rename script can leave the lifted fields stale or land a Tier.* TagLabel inside
   * {@code tags[]}.
   *
   * <p>The shape mirrors {@code ParseTags}: Tier.* is lifted out of {@code tags[]} into
   * {@code tier}, but its FQN is still included in {@code classificationTags} since it's
   * sourced from a Classification — {@code ParseTags} iterates the original list to populate
   * {@code classificationTags}, so the painless equivalent must do the same.
   *
   * <p>Important: {@code ctx._source.tier} is only overwritten when a Tier.* entry is actually
   * found in {@code tags[]}. {@code TaggableIndex.applyTagFields} already strips Tier out of
   * {@code tags[]} into the dedicated {@code tier} field at index time, so docs touched by a
   * tag-mutating painless almost never carry Tier in {@code tags[]}. Unconditionally assigning
   * {@code tier = null} when no Tier was seen would wipe the live-indexed dedicated field —
   * caught by {@code GlossaryRenameCascade.spec.ts}.
   *
   * <p>Every {@code def} here stays inside the guard block. A single tag change can produce both a
   * removal and an addition script, and {@code SearchRepository.getInheritedFieldChanges} appends
   * them into one painless program — so this snippet is concatenated with itself and a declaration
   * at the top level would fail to compile with "Variable [newTags] is already defined".
   */
  String TAG_RESEPARATION_SCRIPT =
      """
      if (ctx._source.containsKey('tags') && ctx._source.tags != null) {
        def newTags = new ArrayList();
        def tier = null;
        def classTags = new ArrayList();
        def glossTags = new ArrayList();
        for (def t : ctx._source.tags) {
          if (t == null || !t.containsKey('tagFQN') || t.tagFQN == null) { continue; }
          if (t.tagFQN.startsWith('Tier.')) {
            tier = t;
          } else {
            newTags.add(t);
          }
          if (t.containsKey('source')) {
            if (t.source == 'Classification') { classTags.add(t.tagFQN); }
            else if (t.source == 'Glossary') { glossTags.add(t.tagFQN); }
          }
        }
        ctx._source.tags = newTags;
        if (tier != null) {
          ctx._source.tier = tier;
        } else if (ctx._source.containsKey('tier')
            && ctx._source.tier instanceof Map
            && ctx._source.tier.containsKey('tagFQN')
            && ctx._source.tier.tagFQN != null
            && ctx._source.tier.containsKey('source')
            && ctx._source.tier.source == 'Classification'
            && !classTags.contains(ctx._source.tier.tagFQN)) {
          classTags.add(ctx._source.tier.tagFQN);
        }
        ctx._source.classificationTags = classTags;
        ctx._source.glossaryTags = glossTags;
      }
      """;

  /**
   * Runs {@code body} on every {@code tags} list nested under an entity's child fields (columns and
   * their children, a container's data-model columns, topic and API schema fields, search-index
   * fields, ML features, pipeline tasks), with the list bound to {@code nestedTags}. Tag renames,
   * deletes and label updates have to reach these copies too: the top-level {@code tags} only holds
   * them merged. The walk is iterative because Painless allows functions only at the top of a
   * script and these snippets get concatenated; the guard block keeps every variable local.
   */
  static String forEachNestedTagList(String body) {
    return """
        if (ctx._source != null) {
          List pending = new ArrayList();
          for (def container : ['columns', 'dataModel', 'messageSchema', 'requestSchema', 'responseSchema', 'fields', 'mlFeatures', 'tasks']) {
            if (ctx._source.containsKey(container) && ctx._source[container] != null) {
              pending.add(ctx._source[container]);
            }
          }
          for (int p = 0; p < pending.size(); p++) {
            def node = pending.get(p);
            if (node instanceof List) {
              for (def item : node) {
                if (item instanceof Map || item instanceof List) {
                  pending.add(item);
                }
              }
            } else if (node instanceof Map) {
              for (def entry : node.entrySet()) {
                def value = entry.getValue();
                if (entry.getKey() == 'tags' && value instanceof List) {
                  def nestedTags = value;
        """
        + body
        + """
                } else if (value instanceof Map || value instanceof List) {
                  pending.add(value);
                }
              }
            }
          }
        }
        """;
  }

  /** Boundary-safe rename of nested tag labels from {@code source}; see the top-level fragment. */
  static String renameNestedTagsScript(String source) {
    return forEachNestedTagList(
        """
                  for (def nestedTag : nestedTags) {
                    if (nestedTag instanceof Map && nestedTag.get('tagFQN') != null
                        && nestedTag.get('source') == '%s') {
                      String nestedFQN = nestedTag.get('tagFQN');
                      if (nestedFQN.equals(params.oldParentFQN)) {
                        nestedTag.put('tagFQN', params.newParentFQN);
                      } else if (nestedFQN.startsWith(params.oldParentFQN + '.')) {
                        nestedTag.put('tagFQN', params.newParentFQN + nestedFQN.substring(params.oldParentFQN.length()));
                      }
                    }
                  }
        """
            .formatted(source));
  }

  String REMOVE_TAGS_CHILDREN_SCRIPT =
      """
      if (ctx._source.tags != null) {
        ctx._source.tags.removeIf(tag -> tag.tagFQN == params.fqn);
      }
      if (ctx._source.tier instanceof Map
          && ctx._source.tier.get('tagFQN') != null
          && params.fqn != null
          && ctx._source.tier.get('tagFQN').toString().equalsIgnoreCase(params.fqn)) {
        ctx._source.remove('tier');
      }
      """
          + forEachNestedTagList(
              """
                  nestedTags.removeIf(nestedTag -> nestedTag instanceof Map && nestedTag.get('tagFQN') == params.fqn);
              """)
          + TAG_RESEPARATION_SCRIPT;

  /**
   * Drops references to {@code params.ids} (lowercase UUIDs) from custom-property values: {@code
   * extension} entries (a single reference or a list), {@code customPropertiesTyped}, and the same
   * fields on every column, topic schema field and nested child. A property left without
   * references is removed.
   * Ids are compared in lower case, since documents written before 2.1 may hold them as sent. The
   * ids are held in a set, so each element of a reference list costs one hash lookup.
   */
  String REMOVE_CUSTOM_PROPERTY_REFERENCES_SCRIPT =
      """
      boolean isDead(def id, Set dead) {
        return id != null && dead.contains(id.toString().toLowerCase());
      }
      boolean dropRefs(Map holder, Set dead) {
        boolean changed = false;
        def ext = holder.get('extension');
        if (ext instanceof Map) {
          List emptied = new ArrayList();
          for (def key : ext.keySet()) {
            def value = ext.get(key);
            if (value instanceof List) {
              if (value.removeIf(r -> r instanceof Map && isDead(r.get('id'), dead))) {
                changed = true;
                if (value.isEmpty()) { emptied.add(key); }
              }
            } else if (value instanceof Map && isDead(value.get('id'), dead)) {
              emptied.add(key);
              changed = true;
            }
          }
          for (def key : emptied) { ext.remove(key); }
        }
        def typed = holder.get('customPropertiesTyped');
        if (typed instanceof List
            && typed.removeIf(e -> e instanceof Map && isDead(e.get('refId'), dead))) {
          changed = true;
        }
        for (def nestedKey : ['columns', 'children', 'schemaFields']) {
          def nested = holder.get(nestedKey);
          if (nested instanceof List) {
            for (def child : nested) {
              if (child instanceof Map && dropRefs(child, dead)) { changed = true; }
            }
          }
        }
        def messageSchema = holder.get('messageSchema');
        if (messageSchema instanceof Map && dropRefs(messageSchema, dead)) { changed = true; }
        return changed;
      }
      Set dead = new HashSet(params.ids);
      if (!dropRefs(ctx._source, dead)) { ctx.op = 'noop'; }
      """;

  String REMOVE_DATA_PRODUCTS_CHILDREN_SCRIPT =
      "ctx._source.dataProducts.removeIf(product -> product.fullyQualifiedName == params.fqn)";

  String UPDATE_DATA_PRODUCT_FQN_SCRIPT =
      """
      if (ctx._source.containsKey('dataProducts') && ctx._source.dataProducts != null) {
        for (int i = 0; i < ctx._source.dataProducts.size(); i++) {
          if (ctx._source.dataProducts[i].containsKey('fullyQualifiedName') &&
              ctx._source.dataProducts[i].fullyQualifiedName == params.oldFqn) {
            ctx._source.dataProducts[i].fullyQualifiedName = params.newFqn;
          }
        }
      }
      """;

  /**
   * Script to update domain references in an entity's domains array. Removes old domains and adds
   * new domains. Used when a data product changes domain and its assets need to be migrated.
   *
   * <p>Params: - oldDomainFqns: List of old domain FQNs to remove - newDomains: List of new domain
   * objects to add
   */
  String UPDATE_ASSET_DOMAIN_SCRIPT =
      """
      if (ctx._source.containsKey('domains') && ctx._source.domains != null) {
        // Remove old domains
        ctx._source.domains.removeIf(domain ->
          domain.containsKey('fullyQualifiedName') &&
          params.oldDomainFqns.contains(domain.fullyQualifiedName));
        // Add new domains only if they don't already exist (check by ID)
        for (def newDomain : params.newDomains) {
          boolean exists = false;
          for (def existingDomain : ctx._source.domains) {
            if (existingDomain.containsKey('id') && existingDomain.id == newDomain.id) {
              exists = true;
              break;
            }
          }
          if (!exists) {
            ctx._source.domains.add(newDomain);
          }
        }
      } else {
        // If domains doesn't exist, create it with new domains
        ctx._source.domains = params.newDomains;
      }
      """;

  /**
   * Script to update domain FQNs in an entity's domains array during domain rename.
   * Updates the fullyQualifiedName field in-place for matching domains.
   *
   * <p>Params: - oldDomainFqns: List of old domain FQNs (parallel to newDomains) - newDomains: List
   * of new domain objects with updated FQNs
   */
  String UPDATE_ASSET_DOMAIN_FQN_SCRIPT =
      """
      if (ctx._source.containsKey('domains') && ctx._source.domains != null) {
        for (int i = 0; i < ctx._source.domains.size(); i++) {
          if (ctx._source.domains[i].containsKey('fullyQualifiedName')) {
            String currentFqn = ctx._source.domains[i].fullyQualifiedName;
            for (int j = 0; j < params.oldDomainFqns.size(); j++) {
              if (currentFqn.equals(params.oldDomainFqns[j])) {
                // Update all fields from the new domain object
                def newDomain = params.newDomains[j];
                if (newDomain.containsKey('id')) {
                  ctx._source.domains[i].id = newDomain.id;
                }
                ctx._source.domains[i].fullyQualifiedName = newDomain.fullyQualifiedName;
                if (newDomain.containsKey('name')) {
                  ctx._source.domains[i].name = newDomain.name;
                }
                if (newDomain.containsKey('displayName')) {
                  ctx._source.domains[i].displayName = newDomain.displayName;
                }
                break;
              }
            }
          }
        }
      }
      """;

  String UPDATE_CERTIFICATION_SCRIPT =
      """
      if (ctx._source.certification != null && ctx._source.certification.tagLabel != null) {
        ctx._source.certification.tagLabel.style = params.style;
        ctx._source.certification.tagLabel.description = params.description;
        ctx._source.certification.tagLabel.tagFQN = params.tagFQN;
        ctx._source.certification.tagLabel.name = params.name;
      }
      """;

  // Cascade variant: full-object replace (handles add/update) plus removal on
  // null params, so child docs stay in sync when a parent's cert is added,
  // changed, or removed.
  String CASCADE_CERTIFICATION_SCRIPT =
      """
      if (params.certification == null) {
        ctx._source.remove('certification');
      } else {
        ctx._source.certification = params.certification;
      }
      """;

  String CASCADE_SERVICE_STYLE_SCRIPT =
      """
      if (ctx._source.service != null) {
        if (params.style == null) {
          ctx._source.service.remove('style');
        } else {
          ctx._source.service.style = params.style;
        }
      }
      """;

  // FQN-boundary aware, idempotent rewrite of a single tagFQN. A bare
  // startsWith + replace is NOT idempotent when the new FQN keeps the old one
  // as a prefix (rename "a" -> "a b"): running it twice turns "a b" into
  // "a b b", dropping the asset from the term (issue #28696). Matching only an
  // exact FQN or a real "oldFQN." child boundary makes a replay a no-op and
  // never touches a sibling that merely shares a textual prefix (e.g. "a" must
  // not rewrite "ab").
  String UPDATE_TAG_FQN_BY_PREFIX_FRAGMENT =
      """
            String currentFQN = ctx._source.tags[i].tagFQN;
            if (currentFQN != null && currentFQN.equals(params.oldParentFQN)) {
              ctx._source.tags[i].tagFQN = params.newParentFQN;
            } else if (currentFQN != null && currentFQN.startsWith(params.oldParentFQN + '.')) {
              ctx._source.tags[i].tagFQN = params.newParentFQN + currentFQN.substring(params.oldParentFQN.length());
            }
      """;

  String UPDATE_GLOSSARY_TERM_TAG_FQN_BY_PREFIX_SCRIPT =
      """
      if (ctx._source.containsKey('tags')) {
        for (int i = 0; i < ctx._source.tags.size(); i++) {
          if (ctx._source.tags[i].containsKey('tagFQN') &&
              ctx._source.tags[i].containsKey('source') &&
              ctx._source.tags[i].source == 'Glossary') {
      """
          + UPDATE_TAG_FQN_BY_PREFIX_FRAGMENT
          + """
          }
        }
      }
      """
          + renameNestedTagsScript("Glossary")
          + TAG_RESEPARATION_SCRIPT;

  String UPDATE_TIER_FQN_BY_PREFIX_FRAGMENT =
      """
      if (ctx._source.containsKey('tier')
          && ctx._source.tier instanceof Map
          && ctx._source.tier.containsKey('tagFQN')
          && ctx._source.tier.tagFQN != null
          && ctx._source.tier.containsKey('source')
          && ctx._source.tier.source == 'Classification') {
        String currentTierFQN = ctx._source.tier.tagFQN;
        if (currentTierFQN.equals(params.oldParentFQN)) {
          ctx._source.tier.tagFQN = params.newParentFQN;
        } else if (currentTierFQN.startsWith(params.oldParentFQN + '.')) {
          ctx._source.tier.tagFQN = params.newParentFQN + currentTierFQN.substring(params.oldParentFQN.length());
        }
      }
      """;

  String UPDATE_CLASSIFICATION_TAG_FQN_BY_PREFIX_SCRIPT =
      """
      if (ctx._source.containsKey('tags') && ctx._source.tags != null) {
        for (int i = 0; i < ctx._source.tags.size(); i++) {
          if (ctx._source.tags[i].containsKey('tagFQN') &&
              ctx._source.tags[i].containsKey('source') &&
              ctx._source.tags[i].source == 'Classification') {
      """
          + UPDATE_TAG_FQN_BY_PREFIX_FRAGMENT
          + """
          }
        }
      }
      """
          + UPDATE_TIER_FQN_BY_PREFIX_FRAGMENT
          + renameNestedTagsScript("Classification")
          + TAG_RESEPARATION_SCRIPT;

  // The selecting query is a prefix match, so it also picks up a sibling whose FQN merely starts
  // with the same text (moving "Plan" would otherwise rewrite "Planning"). Rewrite only an FQN that
  // equals the old parent or sits under it at a real "." boundary, so those siblings are a no-op.
  // The outer variable is docFQN, not currentFQN: the tag fragment appended below declares its own
  // currentFQN, and Painless rejects a redeclaration — reusing the name fails the whole script.
  String UPDATE_FQN_PREFIX_SCRIPT =
      """
                  String docFQN = ctx._source.fullyQualifiedName;
                  if (docFQN != null &&
                      (docFQN.equals(params.oldParentFQN) || docFQN.startsWith(params.oldParentFQN + '.'))) {
                  String updatedFQN = params.newParentFQN + docFQN.substring(params.oldParentFQN.length());
                  ctx._source.fullyQualifiedName = updatedFQN;
                  ctx._source.fqnDepth = updatedFQN.splitOnToken('.').length;
                  if (ctx._source.containsKey('parent')) {
                    if (ctx._source.parent.containsKey('fullyQualifiedName')) {
                      String parentFQN = ctx._source.parent.fullyQualifiedName;
                      if (parentFQN != null &&
                          (parentFQN.equals(params.oldParentFQN) || parentFQN.startsWith(params.oldParentFQN + '.'))) {
                        ctx._source.parent.fullyQualifiedName = params.newParentFQN + parentFQN.substring(params.oldParentFQN.length());
                      }
                    }
                  }
                  }
                  if (ctx._source.containsKey('classification')) {
                    String classificationFQN = ctx._source.classification.fullyQualifiedName;
                    if (classificationFQN != null &&
                        (classificationFQN.equals(params.oldParentFQN) || classificationFQN.startsWith(params.oldParentFQN + '.'))) {
                      ctx._source.classification.fullyQualifiedName = params.newParentFQN + classificationFQN.substring(params.oldParentFQN.length());
                      if (ctx._source.classification.containsKey('name')) {
                        ctx._source.classification.name = params.newParentFQN;
                      }
                    }
                  }
                  if (ctx._source.containsKey('tags') && ctx._source.tags != null) {
                    for (int i = 0; i < ctx._source.tags.size(); i++) {
                      if (ctx._source.tags[i].containsKey('tagFQN')) {
                  """
          + UPDATE_TAG_FQN_BY_PREFIX_FRAGMENT
          + """
                      }
                    }
                  }
                  """
          + UPDATE_TIER_FQN_BY_PREFIX_FRAGMENT
          + TAG_RESEPARATION_SCRIPT;

  String REMOVE_LINEAGE_SCRIPT =
      """
      if (ctx._source.upstreamLineage != null) {
        def removedKeys = new HashSet();
        for (def lineage : ctx._source.upstreamLineage) {
          if (params.docUniqueId.equals(lineage.docUniqueId) && lineage.containsKey('sqlQueryKey')) {
            removedKeys.add(lineage.sqlQueryKey);
          }
        }
        ctx._source.upstreamLineage.removeIf(lineage -> params.docUniqueId.equals(lineage.docUniqueId));
        if (!removedKeys.isEmpty() && ctx._source.containsKey('lineageSqlQueries') && ctx._source.lineageSqlQueries != null) {
          def sqlMap = ctx._source.lineageSqlQueries;
          def usedKeys = new HashSet();
          for (def lineage : ctx._source.upstreamLineage) {
            if (lineage.containsKey('sqlQueryKey')) {
              usedKeys.add(lineage.sqlQueryKey);
            }
          }
          removedKeys.removeAll(usedKeys);
          for (def key : removedKeys) {
            sqlMap.remove(key);
          }
        }
      }
      """;

  String REMOVE_ENTITY_RELATIONSHIP =
      """
      if (ctx._source.upstreamEntityRelationship != null) {
        ctx._source.upstreamEntityRelationship.removeIf(relationship -> relationship.docId == params.docId);
      }
      """;

  String ADD_UPDATE_LINEAGE =
      """
      // Dedup sqlQuery into the doc-level lineageSqlQueries map.
      // If the incoming edge carries a sqlQuery, store it once in lineageSqlQueries
      // keyed by a sequential integer, then replace sqlQuery with sqlQueryKey on the edge.
      def rawSql = params.lineageData['sqlQuery'];
      Map edgeData;
      if (rawSql != null && !rawSql.isEmpty()) {
        if (!ctx._source.containsKey('lineageSqlQueries') || ctx._source['lineageSqlQueries'] == null) {
          ctx._source['lineageSqlQueries'] = new HashMap();
        }
        def sqlMap = ctx._source['lineageSqlQueries'];
        def sqlKey = null;
        for (def entry : sqlMap.entrySet()) {
          if (entry.getValue().equals(rawSql)) {
            sqlKey = entry.getKey();
            break;
          }
        }
        if (sqlKey == null) {
          def maxKey = 0;
          for (def k : sqlMap.keySet()) {
            def kInt = Integer.parseInt(k);
            if (kInt > maxKey) maxKey = kInt;
          }
          sqlKey = String.valueOf(maxKey + 1);
          sqlMap.put(sqlKey, rawSql);
        }
        edgeData = new HashMap();
        edgeData.putAll(params.lineageData);
        edgeData.put('sqlQueryKey', sqlKey);
        edgeData.remove('sqlQuery');
      } else {
        edgeData = new HashMap();
        edgeData.putAll(params.lineageData);
      }
      if (ctx._source.upstreamLineage == null) {
        ctx._source.upstreamLineage = new ArrayList();
      }
      // Replace or add the edge, capturing the old sqlQueryKey for cleanup.
      def oldSqlQueryKey = null;
      boolean docIdExists = false;
      for (int i = 0; i < ctx._source.upstreamLineage.size(); i++) {
        if (ctx._source.upstreamLineage[i].docUniqueId.equalsIgnoreCase(params.lineageData.docUniqueId)) {
          if (ctx._source.upstreamLineage[i].containsKey('sqlQueryKey')) {
            oldSqlQueryKey = ctx._source.upstreamLineage[i].sqlQueryKey;
          }
          def old = ctx._source.upstreamLineage[i];
          def carryCreatedAt = old.get('createdAt');
          def carryCreatedBy = old.get('createdBy');
          def newCreatedAt = edgeData.get('createdAt');
          if (carryCreatedAt != null && (newCreatedAt == null || carryCreatedAt < newCreatedAt)) {
            edgeData.put('createdAt', carryCreatedAt);
            if (carryCreatedBy != null) edgeData.put('createdBy', carryCreatedBy);
          }
          def carryUpdatedAt = old.get('updatedAt');
          def carryUpdatedBy = old.get('updatedBy');
          def newUpdatedAt = edgeData.get('updatedAt');
          if (carryUpdatedAt != null && (newUpdatedAt == null || carryUpdatedAt > newUpdatedAt)) {
            edgeData.put('updatedAt', carryUpdatedAt);
            if (carryUpdatedBy != null) edgeData.put('updatedBy', carryUpdatedBy);
          }
          ctx._source.upstreamLineage[i] = edgeData;
          docIdExists = true;
          break;
        }
      }
      if (!docIdExists) {
        ctx._source.upstreamLineage.add(edgeData);
      }
      // Prune the old SQL key if it changed and is no longer used by any edge.
      if (oldSqlQueryKey != null && !oldSqlQueryKey.equals(edgeData.containsKey('sqlQueryKey') ? edgeData.get('sqlQueryKey') : null)) {
        boolean stillUsed = false;
        for (def lineage : ctx._source.upstreamLineage) {
          if (lineage.containsKey('sqlQueryKey') && oldSqlQueryKey.equals(lineage.sqlQueryKey)) {
            stillUsed = true;
            break;
          }
        }
        if (!stillUsed && ctx._source.containsKey('lineageSqlQueries') && ctx._source.lineageSqlQueries != null) {
          ctx._source.lineageSqlQueries.remove(oldSqlQueryKey);
        }
      }
      """;

  // The script is used for updating the entityRelationship attribute of the entity in ES
  // It checks if any duplicate entry is present based on the docId and updates only if it is not
  // present
  // The match query is caller-supplied, and upstreamEntityRelationship is seeded only by
  // TableIndex, so the script cannot assume the field exists on every matched doc.
  String ADD_UPDATE_ENTITY_RELATIONSHIP =
      """
      if (ctx._source.upstreamEntityRelationship == null) {
        ctx._source.upstreamEntityRelationship = new ArrayList();
      }
      boolean docIdExists = false;
      for (int i = 0; i < ctx._source.upstreamEntityRelationship.size(); i++) {
        if (ctx._source.upstreamEntityRelationship[i].docId.equalsIgnoreCase(params.entityRelationshipData.docId)) {
          ctx._source.upstreamEntityRelationship[i] = params.entityRelationshipData;
          docIdExists = true;
          break;
        }
      }
      if (!docIdExists) {
        ctx._source.upstreamEntityRelationship.add(params.entityRelationshipData);
      }
      """;

  String UPDATE_ADDED_DELETE_GLOSSARY_TAGS =
      """
        if (ctx._source.tags != null) {
            for (int i = ctx._source.tags.size() - 1; i >= 0; i--) {
                if (params.tagDeleted != null) {
                    for (int j = 0; j < params.tagDeleted.size(); j++) {
                        if (ctx._source.tags[i].tagFQN.equalsIgnoreCase(params.tagDeleted[j].tagFQN)) {
                            ctx._source.tags.remove(i);
                            break;
                        }
                    }
                }
            }
        }

        if (ctx._source.tags == null) {
            ctx._source.tags = [];
        }

        if (params.tagAdded != null) {
            ctx._source.tags.addAll(params.tagAdded);
        }

        Set seen = new HashSet();
        List uniqueTags = [];

        for (def tag : ctx._source.tags) {
            if (!seen.contains(tag.tagFQN)) {
                seen.add(tag.tagFQN);
                uniqueTags.add(tag);
            }
        }

        Collections.sort(uniqueTags, (o1, o2) -> o1.tagFQN.compareTo(o2.tagFQN));
        ctx._source.tags = uniqueTags;
        """
          + TAG_RESEPARATION_SCRIPT;

  String REMOVE_TEST_SUITE_CHILDREN_SCRIPT =
      "ctx._source.testSuites.removeIf(suite -> suite.id == params.suiteId)";

  String ADD_OWNERS_SCRIPT =
      """
      if (ctx._source.owners == null || ctx._source.owners.isEmpty() ||
          (ctx._source.owners.size() > 0 && ctx._source.owners[0] != null && ctx._source.owners[0].inherited == true)) {
        ctx._source.owners = params.updatedOwners;
      }
      """;

  /**
   * Script to update domain entity FQNs by prefix replacement.
   * Updates the domain's fullyQualifiedName and parent.fullyQualifiedName if they start with oldFqn.
   *
   * <p>Params:
   * - oldFqn: Old domain FQN prefix to replace
   * - newFqn: New domain FQN prefix
   */
  String UPDATE_DOMAIN_FQN_BY_PREFIX_SCRIPT =
      """
      if (ctx._source.containsKey('fullyQualifiedName')) {
        String fqn = ctx._source.fullyQualifiedName;
        if (fqn.equals(params.oldFqn) || fqn.startsWith(params.oldFqn + '.')) {
          ctx._source.fullyQualifiedName = params.newFqn + fqn.substring(params.oldFqn.length());
        }
      }
      if (ctx._source.containsKey('parent') && ctx._source.parent != null && ctx._source.parent.containsKey('fullyQualifiedName')) {
        String parentFqn = ctx._source.parent.fullyQualifiedName;
        if (parentFqn.equals(params.oldFqn) || parentFqn.startsWith(params.oldFqn + '.')) {
          ctx._source.parent.fullyQualifiedName = params.newFqn + parentFqn.substring(params.oldFqn.length());
        }
      }
      """;

  /**
   * Script to update domain references in asset entities by prefix replacement.
   * Updates any domain in the domains array where fullyQualifiedName starts with oldFqn.
   *
   * <p>Params:
   * - oldFqn: Old domain FQN prefix to replace
   * - newFqn: New domain FQN prefix
   */
  String UPDATE_ASSET_DOMAIN_FQN_BY_PREFIX_SCRIPT =
      """
      if (ctx._source.containsKey('domains') && ctx._source.domains != null) {
        for (int i = 0; i < ctx._source.domains.size(); i++) {
          if (ctx._source.domains[i].containsKey('fullyQualifiedName')) {
            String fqn = ctx._source.domains[i].fullyQualifiedName;
            if (fqn.equals(params.oldFqn) || fqn.startsWith(params.oldFqn + '.')) {
              ctx._source.domains[i].fullyQualifiedName = params.newFqn + fqn.substring(params.oldFqn.length());
            }
          }
        }
      }
      """;

  String PROPAGATE_TEST_SUITES_SCRIPT = "ctx._source.testSuites = params.testSuites";

  String REMOVE_OWNERS_SCRIPT =
      """
      if (ctx._source.owners != null) {
        ctx._source.owners.removeIf(owner -> owner.inherited == true);
        ctx._source.owners.addAll(params.deletedOwners);
      }
      """;

  String REMOVE_DOMAINS_SCRIPT =
      """
      if (ctx._source.domains != null) {
        ctx._source.domains.removeIf(domain -> domain.inherited == true);
        ctx._source.domains.addAll(params.deletedDomains);
      }
      """;

  // Script for propagating followers to TestCases from their parent tables.
  // TestCases can only have inherited followers (no direct followers allowed),
  // so we always replace the entire followers list when propagating.
  // Followers are stored as UUID strings in the search index for efficiency.
  // This script only applies to TestCases - does nothing for other entity types.
  String ADD_FOLLOWERS_SCRIPT =
      """
      if (ctx._source.containsKey('entityType') && ctx._source.entityType == 'testCase') {
        // TestCases can only have inherited followers - always replace
        if (params.containsKey('updatedFollowers') && params.updatedFollowers != null) {
          List followerIds = new ArrayList();
          for (def follower : params.updatedFollowers) {
            if (follower != null && follower.containsKey('id')) {
              followerIds.add(follower.id.toString());
            }
          }
          ctx._source.followers = followerIds;
        }
      }
      // Do nothing for other entity types
      """;

  // Script for removing followers from TestCases when removed from their parent tables.
  // TestCases can only have inherited followers, so when the parent loses followers,
  // we need to update the TestCase's follower list accordingly.
  // Note: removedFollowers contains the REMAINING followers after deletion, not the deleted ones.
  // This script only applies to TestCases - does nothing for other entity types.
  String REMOVE_FOLLOWERS_SCRIPT =
      """
      if (ctx._source.containsKey('entityType') && ctx._source.entityType == 'testCase') {
        // For TestCases, replace with the updated follower list (already has removed followers filtered out)
        if (params.containsKey('removedFollowers') && params.removedFollowers != null) {
          List followerIds = new ArrayList();
          for (def follower : params.removedFollowers) {
            if (follower != null && follower.containsKey('id')) {
              followerIds.add(follower.id.toString());
            }
          }
          ctx._source.followers = followerIds;
        } else {
          // If no followers remain, clear the list
          ctx._source.followers = new ArrayList();
        }
      }
      // Do nothing for other entity types
      """;

  /**
   * Sets {@code params.updates} on and drops {@code params.removes} from every copy of the tag label
   * {@code params.tagFQN}. Removals are a separate list because a null map value does not survive
   * the parameter serialization.
   */
  String UPDATE_TAGS_FIELD_SCRIPT =
      """
      if (ctx._source.tags != null) {
        for (int i = 0; i < ctx._source.tags.size(); i++) {
          if (ctx._source.tags[i].tagFQN == params.tagFQN) {
            for (String field : params.updates.keySet()) {
              if (field != null && params.updates[field] != null) {
                ctx._source.tags[i][field] = params.updates[field];
              }
            }
            if (params.containsKey('removes')) {
              for (String field : params.removes) {
                ctx._source.tags[i].remove(field);
              }
            }
          }
        }
      }
      if (ctx._source.tier instanceof Map && ctx._source.tier.get('tagFQN') == params.tagFQN) {
        for (String field : params.updates.keySet()) {
          if (field != null && params.updates[field] != null) {
            ctx._source.tier[field] = params.updates[field];
          }
        }
        if (params.containsKey('removes')) {
          for (String field : params.removes) {
            ctx._source.tier.remove(field);
          }
        }
      }
      """
          + forEachNestedTagList(
              """
                  for (def nestedTag : nestedTags) {
                    if (nestedTag instanceof Map && nestedTag.get('tagFQN') == params.tagFQN) {
                      for (String field : params.updates.keySet()) {
                        if (field != null && params.updates[field] != null) {
                          nestedTag.put(field, params.updates[field]);
                        }
                      }
                      if (params.containsKey('removes')) {
                        for (String field : params.removes) {
                          nestedTag.remove(field);
                        }
                      }
                    }
                  }
              """);

  /**
   * Overwrites, in the reference lists {@code params.fields}, every copy of the reference {@code
   * params.id} with {@code params.label} (its name, FQN and display name), then rebuilds the owner
   * display names derived from {@code owners}.
   */
  String RELABEL_REFERENCE_COPIES_SCRIPT =
      """
      for (String field : params.fields) {
        def refs = ctx._source[field];
        if (refs instanceof Map && refs.get('id') == params.id) {
          refs.putAll(params.label);
        }
        if (refs instanceof List) {
          for (def ref : refs) {
            if (ref instanceof Map && ref.get('id') == params.id) {
              ref.putAll(params.label);
            }
          }
        }
      }
      if (params.fields.contains('owners') && ctx._source.containsKey('ownerDisplayName')
          && ctx._source.owners instanceof List) {
        List ownerDisplayNames = new ArrayList();
        for (def owner : ctx._source.owners) {
          if (owner instanceof Map && owner.get('displayName') != null
              && owner.get('displayName') != '') {
            ownerDisplayNames.add(owner.get('displayName'));
          }
        }
        ctx._source.ownerDisplayName = ownerDisplayNames;
      }
      """;

  String UPDATE_COLUMN_LINEAGE_SCRIPT =
      """
          if (ctx._source.upstreamLineage != null) {
            for (int i = 0; i < ctx._source.upstreamLineage.length; i++) {
              def lineage = ctx._source.upstreamLineage[i];
              if (lineage == null || lineage.columns == null) continue;

              for (int j = 0; j < lineage.columns.length; j++) {
                def columnMapping = lineage.columns[j];
                if (columnMapping == null) continue;

                if (columnMapping.toColumn != null && params.columnUpdates.containsKey(columnMapping.toColumn)) {
                  columnMapping.toColumn = params.columnUpdates[columnMapping.toColumn];
                }

                if (columnMapping.fromColumns != null) {
                  for (int k = 0; k < columnMapping.fromColumns.length; k++) {
                    def fc = columnMapping.fromColumns[k];
                    if (fc != null && params.columnUpdates.containsKey(fc)) {
                      columnMapping.fromColumns[k] = params.columnUpdates[fc];
                    }
                  }
                }
              }
            }
          }
          """;

  String DELETE_COLUMN_LINEAGE_SCRIPT =
      """
          if (ctx._source.upstreamLineage != null) {
              for (int i = 0; i < ctx._source.upstreamLineage.length; i++) {
                  def lineage = ctx._source.upstreamLineage[i];

                  if (lineage != null && lineage.columns != null) {
                      for (def column : lineage.columns) {
                          if (column != null && column.fromColumns != null) {
                              column.fromColumns.removeIf(fromCol ->\s
                                  fromCol == null || params.deletedFQNs.contains(fromCol)
                              );
                          }
                      }

                      lineage.columns.removeIf(column ->\s
                          column == null ||
                          (column.toColumn != null && params.deletedFQNs.contains(column.toColumn)) ||
                          (column.fromColumns != null && column.fromColumns.isEmpty())
                      );
                  }
              }
          }
          """;

  String RECONCILE_COLUMN_LINEAGE_SCRIPT =
      UPDATE_COLUMN_LINEAGE_SCRIPT
          + "if (!params.deletedFQNs.isEmpty()) {\n"
          + DELETE_COLUMN_LINEAGE_SCRIPT
          + "}\n";

  String NOT_IMPLEMENTED_ERROR_TYPE = "NOT_IMPLEMENTED";

  String ENTITY_RELATIONSHIP_DIRECTION_ENTITY = "entityRelationship.entity.fqnHash.keyword";

  String ENTITY_RELATIONSHIP_DIRECTION_RELATED_ENTITY =
      "entityRelationship.relatedEntity.fqnHash.keyword";

  Set<String> FIELDS_TO_REMOVE_ENTITY_RELATIONSHIP =
      Set.of(
          "suggest",
          "service_suggest",
          "column_suggest",
          "schema_suggest",
          "database_suggest",
          "lifeCycle",
          "fqnParts",
          "chart_suggest",
          "field_suggest",
          "lineage",
          "entityRelationship",
          "customMetrics",
          "descriptionStatus",
          "columnNames",
          "totalVotes",
          "usageSummary",
          "dataProducts",
          "tags",
          "followers",
          "domains",
          "votes",
          "tier",
          "changeDescription");

  Set<String> FIELDS_TO_REMOVE_WHEN_NULL =
      Set.of(
          "tier",
          "certification",
          "metricGroup",
          "primaryEntity",
          "sourceEntity",
          "sourceFile",
          "embedding",
          "textToEmbed",
          "textToLLMContext",
          "fingerprint",
          "parentId",
          "chunkIndex",
          "chunkCount");

  String FIELDS_TO_REMOVE = "fieldsToRemove";

  /** Returns the policy-scoped {@link SearchEngine} port backed by this client. */
  SearchEngine searchEngine();

  /** Returns the {@link RBACConditionEvaluator} bound to this client, if configured. */
  default RBACConditionEvaluator getRbacConditionEvaluator() {
    return null;
  }

  /**
   * The concrete indexes {@code indexExpression} reaches whose {@code owners} field is mapped but
   * not nested ({@link NonNestedOwnerIndexes}).
   */
  NonNestedOwnerIndexes.Found nonNestedOwnerIndexes(String indexExpression) throws IOException;

  boolean isClientAvailable();

  boolean isNewClientAvailable();

  /**
   * True once one of this client's HTTP I/O threads has died. Unlike {@link #isClientAvailable()}
   * it does no I/O and never recovers: only a restart replaces the thread.
   */
  default boolean hasDeadIoThread() {
    return false;
  }

  ElasticSearchConfiguration.SearchType getSearchType();

  <T> T getHighLevelClient();

  Object getLowLevelClient();

  /** Status code + raw response body of a low-level request to the search engine. */
  record RawSearchResponse(int statusCode, String body) {}

  /**
   * Executes a low-level request against the search engine and returns the raw response (the body
   * may be JSON or, for {@code _cat/*}, plain text). Backs the typed {@code /v1/test-support/search}
   * endpoints so integration tests can inspect index internals (counts, aliases, {@code
   * _cat/indices}) against a remote cluster without a direct {@code :9200} connection. Also used
   * for engine-side validation of persona rule filters before persistence.
   */
  default RawSearchResponse rawSearchRequest(String method, String endpoint, String jsonBody)
      throws IOException {
    throw new UnsupportedOperationException(
        "rawSearchRequest is not supported by " + getClass().getSimpleName());
  }

  /**
   * Renders this engine's typed query builders as query DSL JSON, for callers that compose raw
   * requests for {@link #rawSearchRequest}.
   */
  default SearchQueryDsl getQueryDsl() {
    throw new UnsupportedOperationException(
        "getQueryDsl is not supported by " + getClass().getSimpleName());
  }

  default ExecutorService getAsyncExecutor() {
    return asyncExecutor;
  }

  /**
   * Runs a task on the shared async pool. Its thread never serves HTTP, so each task starts and ends
   * with a clean per-request context (e.g. no entity cached on the thread by an earlier task).
   */
  default void submitAsync(Runnable task) {
    getAsyncExecutor().submit(() -> PerRequestContextCleaner.runInCleanContext(task));
  }

  SearchLineageResult searchLineage(SearchLineageRequest lineageRequest) throws IOException;

  LineageVisibility.Graph searchScopedLineageGraph(
      SearchLineageRequest request,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility)
      throws IOException;

  SearchLineageResult searchLineageWithDirection(SearchLineageRequest lineageRequest)
      throws IOException;

  /**
   * {@code request} walked in its direction to decide what a caller may see of it, stopping after
   * the hop at which it holds more than {@code nodeLimit} nodes, the most nodes the caller decides.
   * A client that cannot stop early walks the whole lineage, which decides the same.
   */
  default SearchLineageResult walkLineage(SearchLineageRequest request, int nodeLimit)
      throws IOException {
    return searchLineage(request);
  }

  /**
   * The entity search lineage roots a graph on for {@code fqn}: the indexed document with that FQN,
   * found the way {@link #searchLineage} finds it. Empty when nothing is indexed under the FQN.
   */
  Optional<EntityReference> getLineageRoot(String fqn) throws IOException;

  default LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType)
      throws IOException {
    return getLineagePaginationInfo(
        fqn, upstreamDepth, downstreamDepth, queryFilter, includeDeleted, entityType, null, null);
  }

  default LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime)
      throws IOException {
    return getLineagePaginationInfo(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        includeDeleted,
        entityType,
        startTime,
        endTime,
        null);
  }

  /** {@code rootId} is the root the caller resolved; null finds it by FQN and entity type. */
  LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime,
      UUID rootId)
      throws IOException;

  /**
   * The pagination info of the lineage {@code counted} describes (its root, depths, filter and time
   * window), counting in each direction only the nodes {@code visibility} counts there.
   */
  LineagePaginationInfo getLineagePaginationInfo(
      SearchLineageRequest counted, LineageVisibility visibility) throws IOException;

  SearchLineageResult searchLineageByEntityCount(EntityCountLineageRequest request)
      throws IOException;

  /**
   * {@link #searchLineageByEntityCount(EntityCountLineageRequest)} with its page cut from, and its
   * counts taken over, only the nodes {@code visibility} counts in each direction.
   */
  SearchLineageResult searchLineageByEntityCount(
      EntityCountLineageRequest request, LineageVisibility visibility) throws IOException;

  SearchLineageResult searchPlatformLineage(String index, String queryFilter, boolean deleted)
      throws IOException;

  ResultList listPageHierarchy(
      String parent,
      String pageType,
      SearchSortFilter sortFilter,
      int offset,
      int limit,
      AccessScope scope);

  ResultList listPageHierarchyForActivePage(
      String activeFqn,
      String pageType,
      SearchSortFilter sortFilter,
      int offset,
      int limit,
      AccessScope scope);

  @SuppressWarnings("unused")
  default ResultList searchPageHierarchy(String query, String pageType, int offset, int limit) {
    throw new CustomExceptionMessage(
        Response.Status.NOT_IMPLEMENTED, NOT_IMPLEMENTED_ERROR_TYPE, NOT_IMPLEMENTED_METHOD);
  }

  /* This function takes in Entity Reference, Search for occurances of those  entity across ES, and perform an update for that with reindexing the data from the database to ES */
  void reindexAcrossIndices(String matchingKey, EntityReference sourceRef);

  /**
   * Update data product references in search indexes when a data product is renamed.
   * This updates the fullyQualifiedName in the dataProducts array of all assets.
   */
  default void updateDataProductReferences(String oldFqn, String newFqn) {
    // Default no-op implementation - override in concrete implementations
  }

  void close();

  default es.co.elastic.clients.elasticsearch.core.BulkResponse bulkElasticSearch(
      java.util.List<es.co.elastic.clients.elasticsearch.core.bulk.BulkOperation> operations)
      throws IOException {
    throw new CustomExceptionMessage(
        Response.Status.NOT_IMPLEMENTED, NOT_IMPLEMENTED_ERROR_TYPE, NOT_IMPLEMENTED_METHOD);
  }

  default os.org.opensearch.client.opensearch.core.BulkResponse bulkOpenSearch(
      java.util.List<os.org.opensearch.client.opensearch.core.bulk.BulkOperation> operations)
      throws IOException {
    throw new CustomExceptionMessage(
        Response.Status.NOT_IMPLEMENTED, NOT_IMPLEMENTED_ERROR_TYPE, NOT_IMPLEMENTED_METHOD);
  }

  SearchEntityRelationshipResult searchEntityRelationship(
      SearchEntityRelationshipRequest entityRelationshipRequest) throws IOException;

  SearchEntityRelationshipResult searchEntityRelationshipWithDirection(
      SearchEntityRelationshipRequest entityRelationshipRequest) throws IOException;

  /**
   * Initialize lineage builders that require application settings to be available.
   * This method is called during Phase 2 initialization after settings cache
   * has been initialized and LINEAGE_SETTINGS are available in the database.
   */
  default void initializeLineageBuilders() {
    // Default implementation does nothing - concrete implementations can override
    // This allows backward compatibility for clients that don't need lineage features
  }

  /**
   * Evicts every cached lineage graph whose root, nodes, or edge endpoints reference
   * the given FQN. Callers invoke this after a lineage edge involving the FQN is added
   * or deleted so stale graphs are not served back to the UI.
   *
   * @param fqn Fully qualified name of the entity touched by the mutation
   */
  default void invalidateLineageCache(String fqn) {
    // Default no-op; concrete clients delegate to their LineageGraphBuilder cache
  }

  /**
   * Drops the cached lineage pages and walks a deleted, soft-deleted or restored asset can leave
   * stale: any root's cached page may list it.
   */
  default void invalidateLineageCacheAfterDelete() {
    // Default no-op; concrete clients delegate to their LineageGraphBuilder cache
  }
}
