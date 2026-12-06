package com.scenemind.projects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
@Service
public class ProjectService {
  private final ProjectRepository repo;
  public ProjectService(ProjectRepository repo) { this.repo = repo; }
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
  @Transactional
  public void delete(UUID id, UUID ownerId) { repo.delete(getOwned(id, ownerId)); }
}
