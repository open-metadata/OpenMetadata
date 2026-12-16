package org.openmetadata.service.alerting.content.template.sandbox;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.jknack.handlebars.Context;
import com.github.jknack.handlebars.EscapingStrategy;
import com.github.jknack.handlebars.Handlebars;
import com.github.jknack.handlebars.Template;
import com.github.jknack.handlebars.context.MapValueResolver;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import org.openmetadata.service.alerting.content.template.handlebars.HandlebarsHelper;

/**
 * The one engine that renders templates written by users. A template reads plain data through the
 * helpers it is given and nothing else: no Java object, method, file or other template is reachable
 * from it. See ADR:2026-11-03-user-notification-templates-render-in-a-closed-sandbox.
 */
public final class TemplateSandbox {

  // Parsing dominates a render, and an alert renders the same few templates for every event.
  // A compiled template holds no render state, so one copy serves every event and thread.
  private static final int COMPILED_TEMPLATE_LIMIT = 512;

  private final Handlebars handlebars;
  private final TemplateConstructScanner scanner;
  private final Cache<String, Template> compiledTemplates =
      Caffeine.newBuilder().maximumSize(COMPILED_TEMPLATE_LIMIT).build();

  public TemplateSandbox(List<HandlebarsHelper> helpers) {
    SandboxHelperRegistry registry = new SandboxHelperRegistry();
    this.handlebars =
        new Handlebars(new RefusingTemplateLoader())
            .with(registry)
            .with(EscapingStrategy.HTML_ENTITY);
    helpers.forEach(helper -> helper.register(handlebars));
    registry.seal();
    this.scanner = new TemplateConstructScanner(registry.helperNames());
  }

  /** Refuses a template that does not compile or uses a construct the sandbox does not offer. */
  public void check(String template) throws IOException {
    compile(template);
  }

  public String render(String template, Map<String, Object> context) throws IOException {
    Context data =
        Context.newBuilder(TemplateData.of(context))
            .resolver(MapValueResolver.INSTANCE, ListLengthResolver.INSTANCE)
            .build();
    try {
      return compile(template).apply(data);
    } finally {
      data.destroy();
    }
  }

  private Template compile(String template) throws IOException {
    final Template compiled;
    try {
      compiled = compiledTemplates.get(template, this::compileSupported);
    } catch (UncheckedIOException e) {
      throw e.getCause();
    }
    return compiled;
  }

  private Template compileSupported(String template) {
    scanner.requireSupported(template);
    final Template compiled;
    try {
      compiled = handlebars.compileInline(template);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return compiled;
  }
}
