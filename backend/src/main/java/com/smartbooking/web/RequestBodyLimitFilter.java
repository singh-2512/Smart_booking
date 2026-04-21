package com.smartbooking.web;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.config.AppProperties;
import com.smartbooking.media.MediaProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Caps request body size (SEC-08). The API only accepts small JSON documents, so large
 * bodies are rejected before any parsing or authentication work is spent on them.
 *
 * <p>A declared {@code Content-Length} over the limit is answered immediately with 413. A
 * body without a length (chunked transfer) is counted while it is read; crossing the limit
 * raises {@link PayloadTooLargeException}, which {@link ApiExceptionHandler} maps to 413.
 *
 * <p>The one exception is the photo upload ({@code PUT /api/v1/admin/resources/{id}/photo},
 * RES-12), limited to {@code app.media.max-photo-size} instead.
 */
@ApiProcess
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestBodyLimitFilter extends OncePerRequestFilter {

    private static final Pattern PHOTO_UPLOAD = Pattern.compile("/api/v1/admin/resources/[^/]+/photo");

    private final long defaultLimit;
    private final long photoLimit;
    private final JsonMapper jsonMapper;

    public RequestBodyLimitFilter(AppProperties properties, MediaProperties media, JsonMapper jsonMapper) {
        this.defaultLimit = properties.web().maxRequestBody().toBytes();
        this.photoLimit = media.maxPhotoSize().toBytes();
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long limitBytes = "PUT".equals(request.getMethod()) && PHOTO_UPLOAD.matcher(request.getRequestURI()).matches()
                ? photoLimit : defaultLimit;
        if (request.getContentLengthLong() > limitBytes) {
            response.setStatus(ProblemType.PAYLOAD_TOO_LARGE.status().value());
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            // The unread body is discarded by Tomcat (server.tomcat.max-swallow-size, 2 MB by
            // default), so the client receives this 413 instead of a connection reset.
            jsonMapper.writeValue(response.getOutputStream(), Problems.of(ProblemType.PAYLOAD_TOO_LARGE,
                    tooLargeDetail(limitBytes), request.getRequestURI()));
            return;
        }
        chain.doFilter(new LimitedRequest(request, limitBytes), response);
    }

    static String tooLargeDetail(long limitBytes) {
        return "The request body must not exceed " + limitBytes + " bytes.";
    }

    private static final class LimitedRequest extends HttpServletRequestWrapper {

        private final long limit;
        private ServletInputStream stream;

        LimitedRequest(HttpServletRequest request, long limit) {
            super(request);
            this.limit = limit;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                stream = new CountingInputStream(super.getInputStream(), limit);
            }
            return stream;
        }
    }

    private static final class CountingInputStream extends ServletInputStream {

        private final ServletInputStream delegate;
        private final long limit;
        private long count;

        CountingInputStream(ServletInputStream delegate, long limit) {
            this.delegate = delegate;
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b != -1) {
                add(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = delegate.read(buffer, offset, length);
            if (read > 0) {
                add(read);
            }
            return read;
        }

        private void add(long bytes) throws PayloadTooLargeException {
            count += bytes;
            if (count > limit) {
                throw new PayloadTooLargeException(limit);
            }
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            delegate.setReadListener(listener);
        }
    }
}
