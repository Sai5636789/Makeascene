package com.scenemind.configuration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.auth.User;
import com.scenemind.auth.UserRepository;
import com.scenemind.common.SceneValidator;
import com.scenemind.projects.Project;
import com.scenemind.projects.ProjectRepository;
import com.scenemind.scenes.Scene;
import com.scenemind.scenes.SceneVersion;
import com.scenemind.scenes.SceneVersionRepository;
import com.scenemind.scenes.SceneRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

/**
 * Idempotent demo seeder. Runs on startup (all profiles except "test"), creates
 * only if absent: demo user demo@scenemind.local, project "Demo Studio", scene
 * "Studio Scene" (7 procedural primitives, revision 0). Safe to re-run.
 */
@Component
@Profile("!test")
@Order(1)
public class DemoSeeder implements ApplicationRunner {
  private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);
  private final boolean enabled;
  private final String email;
  private final String password;
  private final UserRepository users;
  private final ProjectRepository projects;
  private final SceneRepository scenes;
  private final SceneVersionRepository versions;
  private final PasswordEncoder encoder;
  private final SceneValidator validator;
  private final ObjectMapper mapper = new ObjectMapper();

  public DemoSeeder(@Value("${scenemind.demo.enabled:true}") boolean enabled,
                    @Value("${scenemind.demo.email}") String email,
                    @Value("${scenemind.demo.password}") String password,
                    UserRepository users, ProjectRepository projects, SceneRepository scenes,
                    SceneVersionRepository versions, PasswordEncoder encoder, SceneValidator validator) {
    this.enabled = enabled; this.email = email; this.password = password;
    this.users = users; this.projects = projects; this.scenes = scenes;
    this.versions = versions; this.encoder = encoder; this.validator = validator;
  }

  @Override @Transactional
  public void run(ApplicationArguments args) {
    if (!enabled) { log.info("Demo seeder disabled"); return; }
    User user = users.findByEmail(email).orElseGet(() -> {
      User u = new User(); u.setEmail(email); u.setPasswordHash(encoder.encode(password)); u.setDisplayName("Demo User");
      log.info("Seeding demo user {}", email);
      return users.save(u);
    });
    Project project = projects.findByOwnerIdOrderByCreatedAtDesc(user.getId()).stream()
        .filter(p -> "Demo Studio".equals(p.getName())).findFirst().orElseGet(() -> {
          Project p = new Project(); p.setOwnerId(user.getId()); p.setName("Demo Studio");
          p.setDescription("Demo project — open Studio Scene to see the sample studio.");
          log.info("Seeding demo project Demo Studio");
          return projects.save(p);
        });
    boolean sceneExists = scenes.findByProjectIdOrderByCreatedAtDesc(project.getId()).stream()
        .anyMatch(s -> "Studio Scene".equals(s.getName()));
    if (sceneExists) { log.info("Demo scene already present, skipping"); return; }
    Scene scene = new Scene();
    scene.setProjectId(project.getId()); scene.setName("Studio Scene");
    ObjectNode doc = buildDemoScene(scene.getId());
    List<String> errors = validator.validate(doc);
    if (!errors.isEmpty()) throw new IllegalStateException("Demo scene failed validation: " + errors);
    scene.setState(validator.write(doc)); scene.setRevision(0);
    scenes.save(scene);
    SceneVersion v = new SceneVersion(); v.setSceneId(scene.getId()); v.setRevision(0); v.setState(scene.getState());
    versions.save(v);
    log.info("Seeded demo scene Studio Scene (7 objects, revision 0)");
  }

  private ObjectNode buildDemoScene(UUID sceneId) {
    ObjectNode doc = mapper.createObjectNode();
    doc.put("sceneId", sceneId.toString());
    doc.put("schemaVersion", 1);
    doc.put("revision", 0);
    doc.put("name", "Studio Scene");
    doc.put("units", "meters");
    ArrayNode objects = mapper.createArrayNode();
    objects.add(obj("Floor", "plane", new double[]{0, 0, 0}, new double[]{-Math.PI / 2, 0, 0}, new double[]{1, 1, 1},
        dims(10.0, 10.0, null, null, null, null), "#3a3f44", 0.0, 0.9, 1.0));
    objects.add(obj("Table", "box", new double[]{0, 0.375, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(1.8, 0.75, 0.9, null, null, null), "#8b5a2b", 0.1, 0.7, 1.0));
    objects.add(obj("Chair Left", "box", new double[]{-1.4, 0.45, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(0.45, 0.9, 0.45, null, null, null), "#5b7a99", 0.0, 0.8, 1.0));
    objects.add(obj("Chair Right", "box", new double[]{1.4, 0.45, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(0.45, 0.9, 0.45, null, null, null), "#5b7a99", 0.0, 0.8, 1.0));
    objects.add(obj("Column", "cylinder", new double[]{-3.5, 1.5, -3.5}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(null, 3.0, null, 0.3, 0.3, 0.35), "#9aa0a6", 0.2, 0.6, 1.0));
    objects.add(obj("Decor Sphere", "sphere", new double[]{0, 1.0, 0}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(null, null, null, 0.25, null, null), "#2563eb", 0.1, 0.3, 1.0));
    objects.add(obj("Roof Cone", "cone", new double[]{2.8, 0.6, -1.5}, new double[]{0, 0, 0}, new double[]{1, 1, 1},
        dims(null, 1.2, null, 0.6, null, null), "#ea580c", 0.0, 0.7, 1.0));
    doc.set("objects", objects);
    ObjectNode lighting = mapper.createObjectNode();
    ObjectNode ambient = mapper.createObjectNode(); ambient.put("intensity", 0.6); ambient.put("color", "#ffffff");
    ObjectNode directional = mapper.createObjectNode(); directional.put("intensity", 1.2); directional.put("color", "#ffffff");
    directional.set("position", mapper.createArrayNode().add(5).add(8).add(5)); directional.put("castShadow", true);
    lighting.set("ambient", ambient); lighting.set("directional", directional);
    doc.set("lighting", lighting);
    ObjectNode env = mapper.createObjectNode(); env.put("backgroundColor", "#1a1d21"); env.put("gridVisible", true); env.put("gridSize", 20);
    doc.set("environment", env);
    return doc;
  }

  private ObjectNode dims(Double width, Double height, Double depth, Double radius, Double radiusTop, Double radiusBottom) {
    ObjectNode d = mapper.createObjectNode();
    if (width != null) d.put("width", width);
    if (height != null) d.put("height", height);
    if (depth != null) d.put("depth", depth);
    if (radius != null) d.put("radius", radius);
    if (radiusTop != null) d.put("radiusTop", radiusTop);
    if (radiusBottom != null) d.put("radiusBottom", radiusBottom);
    return d;
  }

  private ObjectNode obj(String name, String type, double[] pos, double[] rot, double[] scale,
                         ObjectNode dimensions, String color, double metalness, double roughness, double opacity) {
    ObjectNode o = mapper.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", type);
    o.set("position", vec(pos)); o.set("rotation", vec(rot)); o.set("scale", vec(scale));
    o.set("dimensions", dimensions);
    ObjectNode mat = mapper.createObjectNode(); mat.put("color", color); mat.put("metalness", metalness); mat.put("roughness", roughness); mat.put("opacity", opacity);
    o.set("material", mat);
    o.put("visible", true);
    return o;
  }
  private ArrayNode vec(double[] v) { ArrayNode a = mapper.createArrayNode(); for (double d : v) a.add(d); return a; }
}
