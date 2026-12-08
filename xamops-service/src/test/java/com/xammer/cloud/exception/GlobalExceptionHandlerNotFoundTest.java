package com.xammer.cloud.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A path the running build does not map (a frontend deployed ahead of its backend calling an API that is not there
 * yet) must answer 404, not the catch-all 500 that made it look like the backend crashed.
 */
class GlobalExceptionHandlerNotFoundTest {

    @Test
    void anUnmappedPathIsNotFoundNotAServerError() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/xamops/xampulse/accounts/7/instances/add");
        ResponseEntity<?> response = new GlobalExceptionHandler().handleNoResource(
                new NoResourceFoundException(HttpMethod.POST, request.getRequestURI(), "api/xamops/xampulse/accounts/7/instances/add"),
                request);

        assertEquals(404, response.getStatusCode().value());
        assertEquals("Not found", ((Map<?, ?>) response.getBody()).get("message"));
    }
}
