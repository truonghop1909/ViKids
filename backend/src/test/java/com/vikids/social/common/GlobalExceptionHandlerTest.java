package com.vikids.social.common;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

class GlobalExceptionHandlerTest {

    private Logger handlerLogger;
    private Level previousLevel;
    private ListAppender<ILoggingEvent> logAppender;

    @BeforeEach
    void setUp() {
        handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        previousLevel = handlerLogger.getLevel();
        handlerLogger.setLevel(Level.DEBUG);
        logAppender = new ListAppender<>();
        logAppender.start();
        handlerLogger.addAppender(logAppender);
    }

    @AfterEach
    void tearDown() {
        handlerLogger.detachAppender(logAppender);
        handlerLogger.setLevel(previousLevel);
    }

    @Test
    void handleAsyncRequestNotUsable_returnsNullAndLogsAtDebugWithoutError() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        AsyncRequestNotUsableException ex = new AsyncRequestNotUsableException(
                "ServletOutputStream failed to flush",
                new IOException("An established connection was aborted by the software in your host machine")
        );

        ResponseEntity<Void> response = handler.handleAsyncRequestNotUsable(ex);

        assertThat(response).isNull();
        assertThat(logAppender.list)
                .anySatisfy(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
                    assertThat(event.getFormattedMessage()).contains("ServletOutputStream failed to flush");
                });
        assertThat(logAppender.list)
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @Test
    void mockMvc_sseDisconnectWithEventStreamContentType_writesNoJsonAndLogsNoError() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new BrokenSseController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        mockMvc.perform(get("/test/sse-disconnect").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(""));

        assertThat(logAppender.list)
                .anySatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
        assertThat(logAppender.list)
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN));
    }

    @RestController
    static class BrokenSseController {

        @GetMapping(value = "/test/sse-disconnect", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public void disconnect(HttpServletResponse response) throws AsyncRequestNotUsableException {
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            throw new AsyncRequestNotUsableException(
                    "Client disconnected from SSE stream",
                    new IOException("Broken pipe")
            );
        }
    }
}
