package org.openmetadata.service.lineage.sql;

import java.util.List;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO;
import org.openmetadata.service.lineage.sql.LineageTableDAOs.ChangeDAO.Change;
import org.openmetadata.service.lineage.sync.LineageChangeReader;

/** The change log as it is in the database. */
public final class SqlChanges implements LineageChangeReader.Changes {
  @Override
  public long last() {
    return changes().last();
  }

  @Override
  public List<Change> after(final long last, final int limit) {
    return changes().after(last, limit);
  }

  @Override
  public List<Change> find(final List<Long> ids) {
    return changes().find(ids);
  }

  private static ChangeDAO changes() {
    return Entity.getCollectionDAO().lineageChangeDAO();
  }
}
