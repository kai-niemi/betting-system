package se.cloudneutral.betting.customer.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.hateoas.EntityModel;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import se.cloudneutral.betting.customer.web.model.RegistrationRequest;
import static org.assertj.core.api.Assertions.assertThat;

@Tag("unit")
class RegistrationControllerTest {
    @BeforeEach
    void bindRequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(
                new MockHttpServletRequest("GET", "/api/customer/registration")));
    }

    @AfterEach
    void unbindRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void registrationFormPutsNameAndEmailInTheRightFields() {
        // The form passes the email as email and the full name as name, not swapped
        EntityModel<RegistrationRequest> form = new RegistrationController().getRegistrationForm();

        RegistrationRequest request = form.getContent();
        assertThat(request).isNotNull();
        assertThat(request.email()).matches("[a-z]+\\.[a-z]+@betting\\.com").doesNotContain(" ");
        assertThat(request.name()).contains(" ").doesNotContain("@");
        String firstName = request.name().substring(0, request.name().indexOf(' '));
        assertThat(request.email()).startsWith(firstName.toLowerCase() + ".");
    }
}
