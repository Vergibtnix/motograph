package com.vergibtnix.motograph.config;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

/**
 * Fehlertexte aus ResponseStatusException (bewusst fuer Nutzer formuliert, z.B. "Die GPX-Datei ist zu gross")
 * an das Frontend weitergeben. Spring Boot blendet sie standardmaessig aus; andere Exceptions bleiben verborgen.
 */
@RestControllerAdvice
public class ApiErrorAdvice {

    public record ApiError(int status, String error, String message) {}

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiError> handle(ResponseStatusException e) {
        HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
        String error = status != null ? status.getReasonPhrase() : String.valueOf(e.getStatusCode().value());
        return ResponseEntity.status(e.getStatusCode()).headers(e.getHeaders())
                .body(new ApiError(e.getStatusCode().value(), error, e.getReason()));
    }

    /** Foto groesser als spring.servlet.multipart.max-file-size */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> tooLarge(org.springframework.web.multipart.MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(new ApiError(413, HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(), "Die Datei ist zu groß (max. 5 MB)."));
    }
}
