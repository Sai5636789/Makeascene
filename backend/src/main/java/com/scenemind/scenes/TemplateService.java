package com.scenemind.scenes;
import com.scenemind.auth.UserRepository;
import com.scenemind.projects.ProjectRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.List;

/**
 * Read-only listing of the built-in scene templates. Templates live in
 * the demo user's "Templates" project (see {@code TemplateSeeder}) and
 * are shared read-only data like the asset catalog: any authenticated
 * user can list them, no owner check — the list carries no user data.
 * Returns the templates in definition order, omitting any whose scene
 * has not been seeded (e.g. demo seeding disabled). Opening or editing a
 * template scene itself still goes through the normal owner-scoped scene
 * endpoints, so a non-demo user opening one reads 404 — templates are
 * the demo user's scenes.
 */
@Service
public class TemplateService {
  private final String demoEmail;
  private final UserRepository users;
  private final ProjectRepository projects;
  private final SceneRepository scenes;
  private final SceneTemplates templates;

  public TemplateService(@Value("${scenemind.demo.email}") String demoEmail,
                         UserRepository users, ProjectRepository projects,
                         SceneRepository scenes, SceneTemplates templates) {
    this.demoEmail = demoEmail; this.users = users; this.projects = projects;
    this.scenes = scenes; this.templates = templates;
  }

  public List<SceneDtos.TemplateResponse> list() {
    var user = users.findByEmail(demoEmail).orElse(null);
    if (user == null) return List.of();
    var project = projects.findByOwnerIdOrderByCreatedAtDesc(user.getId()).stream()
        .filter(p -> SceneTemplates.PROJECT_NAME.equals(p.getName())).findFirst().orElse(null);
    if (project == null) return List.of();
    var byName = scenes.findByProjectIdOrderByCreatedAtDesc(project.getId()).stream()
        .collect(java.util.stream.Collectors.toMap(Scene::getName, s -> s, (a, b) -> a));
    return templates.definitions().stream()
        .filter(def -> byName.containsKey(def.name()))
        .map(def -> new SceneDtos.TemplateResponse(def.slug(), def.name(), def.description(),
            byName.get(def.name()).getId(), project.getId()))
        .toList();
  }
}
