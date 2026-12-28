package com.cards.api.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

import java.io.IOException;
import java.net.URI;

/**
 * Serializes RFC-9457 {@link ProblemDetail} responses from components that run outside the
 * {@code DispatcherServlet} (security entry points, access denied handlers, rate limiting filter).
 */
public final class ProblemDetailWriter {

    private ProblemDetailWriter() {
    }

    public static void write(ObjectMapper objectMapper,
                             HttpServletRequest request,
                             HttpServletResponse response,
                             HttpStatus status,
                             String title,
                             String detail,
                             URI type) throws IOException {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(title);
        if (type != null) {
            pd.setType(type);
        }
        pd.setInstance(URI.create(request.getRequestURI()));

        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), pd);
    }
}
