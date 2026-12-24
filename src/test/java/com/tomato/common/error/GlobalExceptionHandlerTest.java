package com.tomato.common.error;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = GlobalExceptionHandlerTest.ProbeController.class)
@Import({GlobalExceptionHandlerTest.ProbeController.class, GlobalExceptionHandler.class})
@AutoConfigureMockMvc(addFilters = false)
class GlobalExceptionHandlerTest {

	@Autowired
	private MockMvc mockMvc;

	record SamplePayload(@NotBlank String name, @Min(1) int quantity) {}

	@RestController
	static class ProbeController {

		@GetMapping("/probe/conflict")
		void conflict() {
			throw ApiException.conflict("ILLEGAL_TRANSITION", "Cannot go from PLACED to DELIVERED");
		}

		@GetMapping("/probe/not-found")
		void notFound() {
			throw ApiException.notFound("ORDER_NOT_FOUND", "Order 42 not found");
		}

		@GetMapping("/probe/unprocessable")
		void unprocessable() {
			throw ApiException.unprocessable("IDEMPOTENCY_KEY_REUSED", "Key reused with different payload");
		}

		@GetMapping("/probe/rate-limited")
		void rateLimited() {
			throw ApiException.rateLimited("Too many requests");
		}

		@PostMapping("/probe/validate")
		void validate(@Valid @RequestBody SamplePayload payload) {
		}

		@PostMapping("/probe/idempotent")
		void idempotent(@RequestHeader("Idempotency-Key") String key) {
		}

		@GetMapping("/probe/crash")
		void crash() {
			throw new IllegalStateException("database password=secret");
		}

	}

	@Test
	void mapsConflictApiExceptionTo409WithStandardShape() throws Exception {
		mockMvc.perform(get("/probe/conflict"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("ILLEGAL_TRANSITION"))
				.andExpect(jsonPath("$.error.message").value("Cannot go from PLACED to DELIVERED"));
	}

	@Test
	void mapsNotFoundApiExceptionTo404() throws Exception {
		mockMvc.perform(get("/probe/not-found"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("ORDER_NOT_FOUND"))
				.andExpect(jsonPath("$.error.message").value("Order 42 not found"));
	}

	@Test
	void mapsUnprocessableApiExceptionTo422() throws Exception {
		mockMvc.perform(get("/probe/unprocessable"))
				.andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
	}

	@Test
	void mapsRateLimitedApiExceptionTo429() throws Exception {
		mockMvc.perform(get("/probe/rate-limited"))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
	}

	@Test
	void mapsBeanValidationFailureTo400ValidationFailed() throws Exception {
		mockMvc.perform(post("/probe/validate")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"\",\"quantity\":0}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.error.message").isNotEmpty());
	}

	@Test
	void mapsMissingIdempotencyKeyHeaderToSpecificCode() throws Exception {
		mockMvc.perform(post("/probe/idempotent"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("MISSING_IDEMPOTENCY_KEY"));
	}

	@Test
	void mapsMalformedJsonTo400BadRequest() throws Exception {
		mockMvc.perform(post("/probe/validate")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{not-valid-json"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
	}

	@Test
	void mapsUnmappedRouteTo404InsteadOf500() throws Exception {
		mockMvc.perform(get("/api/eval/actors"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
	}

	@Test
	void hidesInternalDetailsOnUnexpectedException() throws Exception {
		mockMvc.perform(get("/probe/crash"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
				.andExpect(jsonPath("$.error.message").value("Internal server error"));
	}

}
