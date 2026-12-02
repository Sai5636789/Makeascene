package com.scenemind.assets;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.NoSuchElementException;

/** Read access to the seeded procedural asset catalog (Flyway V2). */
@Service
public class CatalogAssetService {
  private final CatalogAssetRepository repo;

  public CatalogAssetService(CatalogAssetRepository repo) { this.repo = repo; }

  public List<CatalogAsset> listAll() { return repo.findAllByOrderByCategoryAscNameAsc(); }

  public List<CatalogAsset> listByCategory(String category) { return repo.findByCategoryOrderByNameAsc(category); }

  public CatalogAsset get(String id) {
    return repo.findById(id).orElseThrow(() -> new NoSuchElementException("Asset not found: " + id));
  }

  public boolean exists(String id) { return id != null && repo.existsById(id); }

  /** Bounding-box dimensions [width, height, depth] in meters for an asset id. */
  public double[] dimensions(String assetId) {
    if (assetId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "assetId is required");
    return get(assetId).dimensions();
  }

  public record CatalogAssetResponse(String id, String name, String category, String description,
                                     List<String> tags, Dimensions dimensions, String thumbnail,
                                     String pivotConvention, String license) {
    public record Dimensions(double width, double height, double depth) {}
    static CatalogAssetResponse from(CatalogAsset a) {
      return new CatalogAssetResponse(a.getId(), a.getName(), a.getCategory(), a.getDescription(),
          a.tagList(), new Dimensions(a.getWidth(), a.getHeight(), a.getDepth()),
          a.getThumbnailRef(), a.getPivotConvention(), a.getLicense());
    }
  }
}
