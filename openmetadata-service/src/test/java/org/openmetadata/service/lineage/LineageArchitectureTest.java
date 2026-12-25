package org.openmetadata.service.lineage;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.belongToAnyOf;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleName;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.apps.bundles.rdf.RdfBatchProcessor;
import org.openmetadata.service.jdbi3.EntityDAO;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.jdbi3.MetricRepository;
import org.openmetadata.service.jdbi3.MlModelRepository;
import org.openmetadata.service.jdbi3.OntologyDAO;
import org.openmetadata.service.jdbi3.PipelineRepository;
import org.openmetadata.service.jdbi3.StoredProcedureRepository;
import org.openmetadata.service.lineage.read.DirectLineageCounts;
import org.openmetadata.service.lineage.read.EdgeDetailsReader;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.sql.LineageRemovals;
import org.openmetadata.service.ontology.NativeOntologyDataGraphService;
import org.openmetadata.service.rdf.RdfRepository;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.util.EntityRelationshipCleanup;
import org.openmetadata.service.util.LineageDomainRollups;
import org.openmetadata.service.util.LineageGraphExplorer;
import org.openmetadata.service.util.LineageUtil;

/**
 * What the lineage packages may know of each other, and who may still read lineage where it was
 * stored before 2.2.
 * ADR:2026-12-24-lineage-is-read-by-one-walker-over-the-tables,
 * ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row
 */
@AnalyzeClasses(
    packages = {"org.openmetadata.service", "org.openmetadata.mcp"},
    importOptions = ImportOption.DoNotIncludeTests.class)
class LineageArchitectureTest {
  private static final String LINEAGE = "org.openmetadata.service.lineage";

  /** Another place to keep edges is a new store. Whoever walks them must not notice. */
  private static final DescribedPredicate<JavaClass> WHERE_EDGES_ARE_KEPT =
      resideInAnyPackage(
              LINEAGE + ".sql..",
              LINEAGE + ".cache..",
              "org.openmetadata.service.search.elasticsearch..",
              "org.openmetadata.service.search.opensearch..")
          .as("where edges are kept");

  /** They read what an edge is shown with, or put a walk together from its stores. */
  private static final DescribedPredicate<JavaClass> READS_SQL =
      belongToAnyOf(EdgeDetailsReader.class, DirectLineageCounts.class, LineageReads.class);

  /**
   * Whoever still reads or writes the relationship rows of lineage. They all have to move to the
   * lineage tables before the release that removes the rows, so this list only gets shorter.
   */
  private static final DescribedPredicate<JavaClass> MOVES_BEFORE_THE_ROWS_GO =
      belongToAnyOf(
              DashboardChartLineageSync.class,
              EntityDAO.class,
              EntityRelationshipCleanup.class,
              GlossaryTermRepository.class,
              LineageDomainRollups.class,
              LineageGraphExplorer.class,
              LineageRemovals.class,
              LineageRepository.class,
              LineageUtil.class,
              MetricRepository.class,
              MlModelRepository.class,
              NativeOntologyDataGraphService.class,
              OntologyDAO.class,
              PipelineRepository.class,
              RdfBatchProcessor.class,
              RdfRepository.class,
              SearchIndex.class,
              StoredProcedureRepository.class)
          .or(simpleName("RdfProjectionLoaders"));

  @ArchTest
  static final ArchRule walksDoNotKnowWhereEdgesAreKept =
      noClasses()
          .that()
          .resideInAnyPackage(LINEAGE + ".model..", LINEAGE + ".store..", LINEAGE + ".read..")
          .and(DescribedPredicate.not(READS_SQL))
          .should()
          .dependOnClassesThat(WHERE_EDGES_ARE_KEPT);

  @ArchTest
  static final ArchRule writesDoNotKnowHowLineageIsRead =
      noClasses()
          .that()
          .resideInAPackage(LINEAGE + ".write..")
          .should()
          .dependOnClassesThat(
              resideInAnyPackage(
                  LINEAGE + ".read..", LINEAGE + ".cache..", "org.openmetadata.service.search.."));

  @ArchTest
  static final ArchRule nobodyElseReadsTheOldRows =
      noClasses()
          .that(DescribedPredicate.not(MOVES_BEFORE_THE_ROWS_GO))
          .and()
          .resideOutsideOfPackage("org.openmetadata.service.migration..")
          .should()
          .accessField(Relationship.class, "UPSTREAM")
          .because("lineage is read with DirectLineage or LineageGraphs, not from its old rows");
}
