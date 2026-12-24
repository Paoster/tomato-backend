package com.tomato.common.error;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(ApiException.class)
	public ResponseEntity<ErrorResponse> onApiException(ApiException ex) {
		return reply(ex.getStatus(), ex.getCode(), ex.getMessage());
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ErrorResponse> onValidation(MethodArgumentNotValidException ex) {
		String detail = ex.getBindingResult().getFieldErrors().stream()
				.map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
				.reduce((a, b) -> a + "; " + b)
				.orElse("Invalid request payload");
		return reply(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ErrorResponse> onConstraint(ConstraintViolationException ex) {
		return reply(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", ex.getMessage());
	}

	@ExceptionHandler(MissingRequestHeaderException.class)
	public ResponseEntity<ErrorResponse> onMissingHeader(MissingRequestHeaderException ex) {
		String code = "Idempotency-Key".equalsIgnoreCase(ex.getHeaderName())
				? "MISSING_IDEMPOTENCY_KEY"
				: "BAD_REQUEST";
		return reply(HttpStatus.BAD_REQUEST, code, "Missing required header: " + ex.getHeaderName());
	}

	@ExceptionHandler({
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			MissingServletRequestParameterException.class
	})
	public ResponseEntity<ErrorResponse> onMalformedInput(Exception ex) {
		return reply(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Malformed request input");
	}

	@ExceptionHandler(NoResourceFoundException.class)
	public ResponseEntity<ErrorResponse> onNoResource(NoResourceFoundException ex) {
		return reply(HttpStatus.NOT_FOUND, "NOT_FOUND", "Endpoint not found");
	}

	@ExceptionHandler(AccessDeniedException.class)
	public ResponseEntity<ErrorResponse> onAccessDenied(AccessDeniedException ex) {
		return reply(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied");
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorResponse> onUnexpected(Exception ex) {
		log.error("Unhandled server error", ex);
		return reply(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Internal server error");
	}

	private ResponseEntity<ErrorResponse> reply(HttpStatus status, String code, String message) {
		return ResponseEntity.status(status).body(ErrorResponse.of(code, message));
	}

}
