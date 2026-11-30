package com.scenemind.projects;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {
  private final ProjectService service;
  public ProjectController(ProjectService service) { this.service = service; }
  @GetMapping
  public List<ProjectDtos.ProjectResponse> list(@RequestAttribute("userId") UUID userId) {
    return service.list(userId).stream().map(ProjectDtos.ProjectResponse::from).toList();
  }
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ProjectDtos.ProjectResponse create(@RequestAttribute("userId") UUID userId, @Valid @RequestBody ProjectDtos.CreateRequest req) {
    return ProjectDtos.ProjectResponse.from(service.create(userId, req));
  }
  @GetMapping("/{id}")
  public ProjectDtos.ProjectResponse get(@RequestAttribute("userId") UUID userId, @PathVariable UUID id) {
    return ProjectDtos.ProjectResponse.from(service.getOwned(id, userId));
  }
  @PutMapping("/{id}")
  public ProjectDtos.ProjectResponse update(@RequestAttribute("userId") UUID userId, @PathVariable UUID id, @Valid @RequestBody ProjectDtos.UpdateRequest req) {
    return ProjectDtos.ProjectResponse.from(service.update(id, userId, req));
  }
  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void delete(@RequestAttribute("userId") UUID userId, @PathVariable UUID id) { service.delete(id, userId); }
}
