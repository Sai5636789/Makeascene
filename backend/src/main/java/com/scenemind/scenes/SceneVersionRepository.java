package com.scenemind.scenes;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;
public interface SceneVersionRepository extends JpaRepository<SceneVersion, UUID> {
  long countBySceneId(UUID sceneId);
}
