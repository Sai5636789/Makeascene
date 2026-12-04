package com.scenemind.common;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;
@RestControllerAdvice
public class GlobalExceptionHandler {
  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest req) {
    String msg = ex.getBindingResult().getFieldErrors().stream()
        .map(e -> e.getField() + ": " + e.getDefaultMessage()).collect(Collectors.joining("; "));
    return error(HttpStatus.BAD_REQUEST, "Validation failed: " + msg, req);
  }
  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<ApiError> handleConstraint(ConstraintViolationException ex, HttpServletRequest req) {
    return error(HttpStatus.BAD_REQUEST, ex.getMessage(), req);
  }
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ApiError> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest req) {
    return error(HttpStatus.BAD_REQUEST, "Malformed JSON request body", req);
  }
  @ExceptionHandler(NoSuchElementException.class)
  public ResponseEntity<ApiError> handleNotFound(NoSuchElementException ex, HttpServletRequest req) {
    return error(HttpStatus.NOT_FOUND, ex.getMessage(), req);
  }
  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ApiError> handleDenied(AccessDeniedException ex, HttpServletRequest req) {
    return error(HttpStatus.FORBIDDEN, "Access denied", req);
  }
  @ExceptionHandler(StaleRevisionException.class)
  public ResponseEntity<StaleRevisionBody> handleStaleRevision(StaleRevisionException ex, HttpServletRequest req) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(StaleRevisionBody.of(ex.getMessage(), ex.getCurrentRevision(), req.getRequestURI()));
  }
  @ExceptionHandler(ActiveAgentRunException.class)
  public ResponseEntity<ActiveAgentRunBody> handleActiveAgentRun(ActiveAgentRunException ex, HttpServletRequest req) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(ActiveAgentRunBody.of(ex.getMessage(), ex.getSceneId(), ex.getRunId(), req.getRequestURI()));
  }
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ApiError> handleStatus(ResponseStatusException ex, HttpServletRequest req) {
    return error(HttpStatus.valueOf(ex.getStatusCode().value()), ex.getReason() == null ? ex.getMessage() : ex.getReason(), req);
  }
  @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ApiError> handleTypeMismatch(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex, HttpServletRequest req) {
    return error(HttpStatus.BAD_REQUEST, "Invalid value for '" + ex.getName() + "': " + ex.getValue(), req);
  }
  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<ApiError> handleState(IllegalStateException ex, HttpServletRequest req) {
    return error(HttpStatus.CONFLICT, ex.getMessage(), req);
  }
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ApiError> handleArg(IllegalArgumentException ex, HttpServletRequest req) {
    return error(HttpStatus.BAD_REQUEST, ex.getMessage(), req);
  }
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiError> handleGeneric(Exception ex, HttpServletRequest req) {
    return error(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error: " + ex.getMessage(), req);
  }
  private ResponseEntity<ApiError> error(HttpStatus s, String msg, HttpServletRequest req) {
    return ResponseEntity.status(s).body(ApiError.of(s.value(), s.getReasonPhrase(), msg, req.getRequestURI()));
  }
}
