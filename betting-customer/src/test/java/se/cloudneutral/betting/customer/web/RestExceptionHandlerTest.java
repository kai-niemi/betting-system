package se.cloudneutral.betting.customer.web;

import java.sql.SQLException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.api.http.WebConstants;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("unit")
class RestExceptionHandlerTest {
    static final String LEAKY = "could not execute statement [ERROR: insert or update on table \"customer\" "
                                + "violates foreign key constraint \"customer_operator_fk\"; "
                                + "Key (email)=('ada@betting.com')] [insert into customer (email,name) values (?,?)]";

    @RestController
    static class Failing {
        @GetMapping("/fk")
        void fk() {
            throw new DataIntegrityViolationException(LEAKY, new SQLException(LEAKY, "23503"));
        }
    }

    private MockMvc mvc;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private final Logger handlerLogger = (Logger) LoggerFactory.getLogger(RestExceptionHandler.class);

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Failing())
                .setControllerAdvice(new RestExceptionHandler())
                .build();
        appender.start();
        handlerLogger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        handlerLogger.detachAppender(appender);
    }

    @Test
    void unmappedIntegrityViolationIsServerErrorWithGenericDetailOnly() throws Exception {
        String body = mvc.perform(get("/fk"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.detail").value(WebConstants.SERVER_ERROR_DETAIL))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("customer_operator_fk", "ada@betting.com", "insert into", "SQL");

        // The full error goes to the server log
        assertThat(appender.list)
                .filteredOn(e -> e.getLevel() == Level.ERROR)
                .singleElement()
                .satisfies(e -> assertThat(e.getThrowableProxy().getMessage()).contains("customer_operator_fk"));
    }
}
