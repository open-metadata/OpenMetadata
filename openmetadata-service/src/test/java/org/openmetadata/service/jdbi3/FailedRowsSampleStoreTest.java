package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.openmetadata.schema.type.Include.ALL;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO.TagLabelWithFQNHash;
import org.openmetadata.service.jdbi3.EntityDataDAOs.TableDAO;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.security.mask.FailedRowsSamplePolicy;
import org.openmetadata.service.util.FullyQualifiedName;

class FailedRowsSampleStoreTest {
  private static final String TABLE_FQN = "service.database.schema.table";
  private static final String COLUMN_FQN = TABLE_FQN + ".ssn";
  private static final String TERM_FQN = "glossary.sensitive";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void derivedLookupFailureCannotBecomePlainPolicy(boolean tableTerm) {
    CollectionDAO dao = mock(CollectionDAO.class);
    TableDAO tables = mock(TableDAO.class);
    TagUsageDAO tags = mock(TagUsageDAO.class, CALLS_REAL_METHODS);
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withFullyQualifiedName(TABLE_FQN)
            .withColumns(
                List.of(
                    new Column()
                        .withName("ssn")
                        .withFullyQualifiedName(COLUMN_FQN)
                        .withDataType(ColumnDataType.STRING)));
    when(dao.tableDAO()).thenReturn(tables);
    when(dao.tagUsageDAO()).thenReturn(tags);
    when(tables.findJsonByIdForUpdate(table.getId(), ALL)).thenReturn(JsonUtils.pojoToJson(table));
    when(tags.getPolicyTagsByPrefix(FullyQualifiedName.buildHash(TABLE_FQN) + "%"))
        .thenReturn(
            List.of(
                usage(tableTerm ? TABLE_FQN : COLUMN_FQN, TERM_FQN, TagLabel.TagSource.GLOSSARY)));
    IllegalStateException unavailable = new IllegalStateException("Glossary usage unavailable");
    when(tags.getPolicyTagsByTargetsInternal(List.of(TERM_FQN))).thenThrow(unavailable);
    FailedRowsSampleStore store = new FailedRowsSampleStore(dao);
    try (MockedStatic<SettingsCache> settings = mockStatic(SettingsCache.class)) {
      settings.when(SettingsCache::isGlossaryTagPropagationEnabled).thenReturn(true);
      assertThrows(IllegalStateException.class, () -> store.lockTable(table.getId()));
      doReturn(List.of(usage(TERM_FQN, "PII.Sensitive", TagLabel.TagSource.CLASSIFICATION)))
          .when(tags)
          .getPolicyTagsByTargetsInternal(List.of(TERM_FQN));
      var recovered = FailedRowsSamplePolicy.baseline(store.lockTable(table.getId()));
      assertTrue(recovered.columns().getFirst().sensitive());
      assertTrue(tableTerm == recovered.sensitive());

      settings.when(SettingsCache::isGlossaryTagPropagationEnabled).thenReturn(false);
      var disabled = FailedRowsSamplePolicy.baseline(store.lockTable(table.getId()));
      assertFalse(disabled.sensitive());
      assertFalse(disabled.columns().getFirst().sensitive());
    }
  }

  private TagLabelWithFQNHash usage(String target, String tag, TagLabel.TagSource source) {
    TagLabelWithFQNHash usage = new TagLabelWithFQNHash();
    usage.setTargetFQNHash(FullyQualifiedName.buildHash(target));
    usage.setSource(source.ordinal());
    usage.setTagFQN(tag);
    usage.setLabelType(TagLabel.LabelType.MANUAL.ordinal());
    usage.setState(TagLabel.State.CONFIRMED.ordinal());
    return usage;
  }
}
