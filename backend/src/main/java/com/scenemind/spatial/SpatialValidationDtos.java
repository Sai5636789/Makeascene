package com.scenemind.spatial;
import java.util.List;

/** Wire shapes for {@link SpatialValidationService#validate}. */
public class SpatialValidationDtos {
  public record ValidationResult(String status, List<Issue> issues, List<Suggestion> suggestions) {}
  public record Issue(String type, String severity, List<String> objectIds, String message, String suggestedCorrection) {}
  public record Suggestion(String objectId, List<Double> suggestedPosition, String reason) {}
}
