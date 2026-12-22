# Lineage Configuration

Configure lineage view settings.

$$section

### Upstream Depth $(id="upstreamDepth")

Display up to 5 nodes of upstream lineage to identify the source (parent levels).
$$

$$section

### Downstream Depth $(id="downstreamDepth")

Display up to 5 nodes of downstream lineage to identify the target (child levels).
$$

$$section

### Lineage Layer $(id="lineageLayer")

Select a lineage layer to view specific data relationships:
- **Entity Lineage**: Displays relationships at the entity level, focusing on higher-level data connections.
- **Column Level Lineage**: Shows lineage at the column level, detailing relationships between individual columns.
- **Data Observability**: Highlights data quality and monitoring insights within the lineage.
- **Architecture Layer**: Shows the architecture layer of each asset, such as bronze, silver or gold, and marks edges that go against the layer order.
$$

$$section

### Architecture Layers $(id="architectureLayers")

Define the ordered layers of your data architecture, such as bronze, silver and gold. Order matters: data should flow from the first layer to the last.

For each layer:
- **Name**: Unique among the layers.
- **Color**: Optional. The color of the layer on the lineage canvas, as a hex code. Left empty, the layer gets a default color for its position.
- **FQN Patterns**: One pattern per line, matched against the whole fully qualified name, ignoring case. `*` matches any characters, dots included. `?` matches one character. For example, `*.*.bronze.*` matches every asset in a `bronze` schema.
- **Tags**: An asset with any of these tags belongs to the layer, for example a dbt tag.

An asset belongs to the first layer, in layer order, that matches it. A layer needs at least one pattern or tag to match anything. Use the test field to check which layer an FQN falls into. You can define up to 10 layers.
$$

$$section

### Pipeline View Mode $(id="pipelineViewMode")

Choose how pipelines are displayed in the lineage view:
- **Node**: Displays pipelines as separate nodes in the graph, providing a detailed view of data flow through each pipeline (Default)
- **Edge**: Represents pipelines as direct connections between nodes, offering a simplified view of data relationships

$$
