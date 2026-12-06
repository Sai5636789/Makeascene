package com.scenemind.configuration;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.auth.User;
import com.scenemind.auth.UserRepository;
import com.scenemind.common.SceneValidator;
import com.scenemind.projects.Project;
import com.scenemind.projects.ProjectRepository;
import com.scenemind.scenes.Scene;
import com.scenemind.scenes.SceneTemplates;
import com.scenemind.scenes.SceneVersion;
import com.scenemind.scenes.SceneVersionRepository;
import com.scenemind.scenes.SceneRepository;
import com.scenemind.spatial.SpatialValidationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

/**
 * Idempotent template seeder. Runs on startup (all profiles except
 * "test"), after {@link DemoSeeder} ({@code @Order(2)} vs its
 * {@code @Order(1)}), and creates only if absent: a "Templates" project
 * for the demo user holding the three template scenes from
 * {@link SceneTemplates}, each at revision 0. Safe to re-run: scenes that
 * already exist by name are left untouched, so edits a user made to a
 * template are never overwritten. Every template document is validated
 * against the JSON schema AND the spatial validator before it is written
 * — a template that fails either check fails startup loudly instead of
 * shipping an invalid scene.
 */
@Component
@Profile("!test")
@Order(2)
public class TemplateSeeder implements ApplicationRunner {
  private static final Logger log = LoggerFactory.getLogger(TemplateSeeder.class);
  private final boolean enabled;
  private final String demoEmail;
  private final UserRepository users;
  private final ProjectRepository projects;
  private final SceneRepository scenes;
  private final SceneVersionRepository versions;
  private final SceneValidator validator;
  private final SpatialValidationService spatial;
  private final SceneTemplates templates;

  public TemplateSeeder(@Value("${scenemind.demo.enabled:true}") boolean enabled,
                        @Value("${scenemind.demo.email}") String demoEmail,
                        UserRepository users, ProjectRepository projects, SceneRepository scenes,
                        SceneVersionRepository versions, SceneValidator validator,
                        SpatialValidationService spatial, SceneTemplates templates) {
    this.enabled = enabled; this.demoEmail = demoEmail;
    this.users = users; this.projects = projects; this.scenes = scenes; this.versions = versions;
    this.validator = validator; this.spatial = spatial; this.templates = templates;
  }

  @Override @Transactional
  public void run(ApplicationArguments args) {
    if (!enabled) { log.info("Template seeder disabled (demo seeding off)"); return; }
    User user = users.findByEmail(demoEmail).orElse(null);
    if (user == null) {
      log.warn("Template seeder skipped: demo user {} not found (DemoSeeder runs first)", demoEmail);
      return;
    }
    Project project = projects.findByOwnerIdOrderByCreatedAtDesc(user.getId()).stream()
        .filter(p -> SceneTemplates.PROJECT_NAME.equals(p.getName())).findFirst().orElseGet(() -> {
          Project p = new Project(); p.setOwnerId(user.getId()); p.setName(SceneTemplates.PROJECT_NAME);
          p.setDescription("Ready-made starting scenes built only from the procedural asset catalog.");
          log.info("Seeding Templates project for {}", demoEmail);
          return projects.save(p);
        });
    List<String> existing = scenes.findByProjectIdOrderByCreatedAtDesc(project.getId()).stream()
        .map(Scene::getName).toList();
    for (SceneTemplates.TemplateDefinition def : templates.definitions()) {
      if (existing.contains(def.name())) { log.info("Template scene '{}' already present, skipping", def.name()); continue; }
      Scene scene = new Scene();
      scene.setProjectId(project.getId()); scene.setName(def.name());
      ObjectNode doc = templates.build(def.slug(), scene.getId());
      List<String> errors = validator.validate(doc);
      if (!errors.isEmpty())
        throw new IllegalStateException("Template '" + def.slug() + "' failed schema validation: " + errors);
      var result = spatial.validate(doc);
      if (!"VALID".equals(result.status()))
        throw new IllegalStateException("Template '" + def.slug() + "' failed spatial validation: " + result.issues());
      scene.setState(validator.write(doc)); scene.setRevision(0);
      scenes.save(scene);
      SceneVersion v = new SceneVersion(); v.setSceneId(scene.getId()); v.setRevision(0); v.setState(scene.getState());
      versions.save(v);
      log.info("Seeded template scene '{}' ({} objects, revision 0)", def.name(), doc.path("objects").size());
    }
  }
}
