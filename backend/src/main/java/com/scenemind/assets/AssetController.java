package com.scenemind.assets;
import com.scenemind.projects.ProjectService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
/** Day 1 assets are metadata rows only — no file upload yet. */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/assets")
public class AssetController {
  private final AssetRepository repo;
  private final ProjectService projects;
  public AssetController(AssetRepository repo, ProjectService projects) { this.repo = repo; this.projects = projects; }
  public record CreateRequest(@NotBlank String name, @NotBlank String type, String url) {}
  public record AssetResponse(UUID id, UUID projectId, String name, String type, String url, Instant createdAt) {
    static AssetResponse from(Asset a) { return new AssetResponse(a.getId(), a.getProjectId(), a.getName(), a.getType(), a.getUrl(), a.getCreatedAt()); }
  }
  @GetMapping
  public List<AssetResponse> list(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId) {
    projects.getOwned(projectId, userId);
    return repo.findByProjectIdOrderByCreatedAtDesc(projectId).stream().map(AssetResponse::from).toList();
  }
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public AssetResponse create(@RequestAttribute("userId") UUID userId, @PathVariable UUID projectId, @Valid @RequestBody CreateRequest req) {
    projects.getOwned(projectId, userId);
    Asset a = new Asset(); a.setProjectId(projectId); a.setName(req.name()); a.setType(req.type()); a.setUrl(req.url());
    return AssetResponse.from(repo.save(a));
  }
}
