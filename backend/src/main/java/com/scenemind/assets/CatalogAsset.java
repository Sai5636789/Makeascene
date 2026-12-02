package com.scenemind.assets;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * One row of the global procedural asset catalog (Flyway V2 seed data).
 * Catalog assets are not project-scoped: every user sees the same 15 items.
 * Geometry is generated procedurally in-app from {@link #dimensions()}; there
 * is no third-party model file behind any catalog id.
 */
@Entity @Table(name = "asset_catalog")
public class CatalogAsset {
  @Id private String id;
  @Column(nullable = false) private String name;
  @Column(nullable = false) private String category;
  @Column(nullable = false) private String description;
  /** Comma-separated tags, stored as one TEXT column. */
  @Column(nullable = false) private String tags;
  @Column(name = "width_m", nullable = false) private double width;
  @Column(name = "height_m", nullable = false) private double height;
  @Column(name = "depth_m", nullable = false) private double depth;
  @Column(name = "thumbnail_ref", nullable = false) private String thumbnailRef;
  @Column(name = "pivot_convention", nullable = false) private String pivotConvention;
  @Column(nullable = false) private String license;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();

  public String getId() { return id; }
  public String getName() { return name; }
  public String getCategory() { return category; }
  public String getDescription() { return description; }
  public List<String> tagList() { return tags == null || tags.isBlank() ? List.of() : Arrays.asList(tags.split(",")); }
  public String getTags() { return tags; }
  public double getWidth() { return width; }
  public double getHeight() { return height; }
  public double getDepth() { return depth; }
  /** Bounding-box dimensions in meters: [width, height, depth]. */
  public double[] dimensions() { return new double[]{width, height, depth}; }
  public String getThumbnailRef() { return thumbnailRef; }
  public String getPivotConvention() { return pivotConvention; }
  public String getLicense() { return license; }
  public Instant getCreatedAt() { return createdAt; }
}
