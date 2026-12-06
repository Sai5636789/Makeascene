package com.scenemind.projects;
import com.scenemind.common.ActiveAgentRunException;
import com.scenemind.scenes.ActiveAgentRunChecker;
import com.scenemind.scenes.SceneRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
@Service
public class ProjectService {
  private final ProjectRepository repo;
  private final SceneRepository scenes;
  private final ActiveAgentRunChecker activeRuns;
  public ProjectService(ProjectRepository repo, SceneRepository scenes, ActiveAgentRunChecker activeRuns) {
    this.repo = repo; this.scenes = scenes; this.activeRuns = activeRuns;
  }
  public List<Project> list(UUID ownerId) { return repo.findByOwnerIdOrderByCreatedAtDesc(ownerId); }
  @Transactional
  public Project create(UUID ownerId, ProjectDtos.CreateRequest req) {
    Project p = new Project(); p.setOwnerId(ownerId); p.setName(req.name()); p.setDescription(req.description());
    return repo.save(p);
  }
  public Project getOwned(UUID id, UUID ownerId) {
    return repo.findByIdAndOwnerId(id, ownerId).orElseThrow(() -> new NoSuchElementException("Project not found"));
  }
  @Transactional
  public Project update(UUID id, UUID ownerId, ProjectDtos.UpdateRequest req) {
    Project p = getOwned(id, ownerId); p.setName(req.name()); p.setDescription(req.description()); p.touch();
    return repo.save(p);
  }
  /**
   * Deletes a project (owner-scoped, cascades to its scenes and their runs).
   * A project holding a scene with an active agent run (QUEUED/RUNNING/
   * VALIDATING) cannot be deleted: the run's next tool-call insert would
   * fail on the cascade-deleted run row, so the delete is rejected with
   * 409 {@code ACTIVE_AGENT_RUN} naming the blocking run and scene —
   * cancel the run first, then delete. This mirrors the scene-delete
   * guard in {@code SceneDomainService}; the check-then-delete window is
   * tiny and the run's quiet-abort path still covers a run created in
   * it (see docs/agent-runs.md).
   */
  @Transactional
  public void delete(UUID id, UUID ownerId) {
    Project project = getOwned(id, ownerId);
    scenes.findByProjectIdOrderByCreatedAtDesc(project.getId()).forEach(scene ->
        activeRuns.activeRunIdForScene(scene.getId()).ifPresent(runId -> {
          throw new ActiveAgentRunException(scene.getId(), runId);
        }));
    repo.delete(project);
  }
}
