package com.scenemind.projects;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
public interface ProjectRepository extends JpaRepository<Project, UUID> {
  List<Project> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);
  Optional<Project> findByIdAndOwnerId(UUID id, UUID ownerId);
}
