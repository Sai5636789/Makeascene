package com.scenemind.assets;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface CatalogAssetRepository extends JpaRepository<CatalogAsset, String> {
  List<CatalogAsset> findAllByOrderByCategoryAscNameAsc();
  List<CatalogAsset> findByCategoryOrderByNameAsc(String category);
}
