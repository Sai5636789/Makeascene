package com.scenemind.assets;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;

/**
 * Global procedural asset catalog. Authenticated (same JWT as the rest of
 * /api/v1/*); the catalog is not project-scoped, so there is no project id
 * in the path. The Day 1 project-scoped asset rows live under
 * /api/v1/projects/{projectId}/assets and are untouched.
 */
@RestController
@RequestMapping("/api/v1/assets")
public class CatalogAssetController {
  private final CatalogAssetService catalog;

  public CatalogAssetController(CatalogAssetService catalog) { this.catalog = catalog; }

  @GetMapping
  public List<CatalogAssetService.CatalogAssetResponse> list(
      @RequestAttribute("userId") UUID userId,
      @RequestParam(required = false) String category) {
    List<CatalogAsset> assets = category == null || category.isBlank()
        ? catalog.listAll() : catalog.listByCategory(category);
    return assets.stream().map(CatalogAssetService.CatalogAssetResponse::from).toList();
  }

  @GetMapping("/{id}")
  public CatalogAssetService.CatalogAssetResponse get(
      @RequestAttribute("userId") UUID userId, @PathVariable String id) {
    return CatalogAssetService.CatalogAssetResponse.from(catalog.get(id));
  }
}
