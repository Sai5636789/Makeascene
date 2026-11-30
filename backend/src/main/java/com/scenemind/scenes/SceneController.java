package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;
@RestController
@RequestMapping("/api/v1/projects/{projectId}/scenes")
public class SceneController {
  private final SceneService service;
  public SceneController(SceneService service) { this.service = service; }
  @GetMapping
  public List<SceneDtos.SceneResponse> list(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId) {
    return service.list(projectId, userId).stream().map(service::toResponse).toList();
  }
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public SceneDtos.SceneResponse create(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId,
                                        @Valid @RequestBody SceneDtos.CreateRequest req) {
    return service.toResponse(service.create(projectId, userId, req.name()));
  }
  @GetMapping("/{sceneId}")
  public SceneDtos.SceneResponse get(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId, @PathVariable UUID sceneId) {
    return service.toResponse(service.get(projectId, sceneId, userId));
  }
  @PutMapping("/{sceneId}")
  public SceneDtos.SceneResponse save(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId,
                                      @PathVariable UUID sceneId, @RequestBody JsonNode doc) {
    return service.toResponse(service.save(projectId, sceneId, userId, doc));
  }
  @DeleteMapping("/{sceneId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId, @PathVariable UUID sceneId) {
    service.delete(projectId, sceneId, userId);
  }
}
