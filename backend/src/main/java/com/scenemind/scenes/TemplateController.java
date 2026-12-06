package com.scenemind.scenes;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/**
 * {@code GET /api/v1/templates} — read-only list of the built-in scene
 * templates (id, name, description, sceneId, projectId). Authenticated
 * but not owner-scoped (shared read-only data, like the asset catalog);
 * the frontend opens a template with {@code GET /api/v1/scenes/{sceneId}}
 * and edits it like any other scene. Returns {@code []} when no
 * templates have been seeded (demo seeding disabled).
 */
@RestController
@RequestMapping("/api/v1/templates")
public class TemplateController {
  private final TemplateService service;

  public TemplateController(TemplateService service) { this.service = service; }

  @GetMapping
  public List<SceneDtos.TemplateResponse> list() {
    return service.list();
  }
}
