package com.tomato.common.error;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityErrorHandlersTest {

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final SecurityErrorHandlers handlers = new SecurityErrorHandlers(jsonMapper);

	@Test
	void commenceWrites401UnauthenticatedJson() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();

		handlers.commence(request, response, new InsufficientAuthenticationException("No token"));

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentType()).startsWith("application/json");
		ErrorResponse body = jsonMapper.readValue(response.getContentAsString(), ErrorResponse.class);
		assertThat(body.error().code()).isEqualTo("UNAUTHENTICATED");
		assertThat(body.error().message()).isEqualTo("Authentication required");
	}

	@Test
	void handleWrites403ForbiddenJson() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();

		handlers.handle(request, response, new AccessDeniedException("Wrong role"));

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(response.getContentType()).startsWith("application/json");
		ErrorResponse body = jsonMapper.readValue(response.getContentAsString(), ErrorResponse.class);
		assertThat(body.error().code()).isEqualTo("FORBIDDEN");
		assertThat(body.error().message()).isEqualTo("Access denied");
	}

}
