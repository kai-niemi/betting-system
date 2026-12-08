package se.cloudneutral.betting.customer.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.util.Pair;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.IanaLinkRelations;
import org.springframework.hateoas.Link;
import org.springframework.hateoas.MediaTypes;
import org.springframework.hateoas.mediatype.Affordances;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.http.WritablePayloadMetadata;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.core.idempotency.IdempotencyRequest;
import se.cloudneutral.betting.core.idempotency.IdempotencyResult;
import se.cloudneutral.betting.core.idempotency.IdempotencyService;
import se.cloudneutral.betting.core.util.RandomData;
import se.cloudneutral.betting.customer.service.RegistrationService;
import se.cloudneutral.betting.customer.web.model.CustomerModel;
import se.cloudneutral.betting.customer.web.model.RegistrationRequest;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(value = "/api/customer/registration",
        produces = {MediaTypes.HAL_JSON_VALUE, MediaTypes.HAL_FORMS_JSON_VALUE})
public class RegistrationController extends AbstractCustomerController {
    @Autowired
    private RegistrationService registrationService;

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private HttpServletRequest httpRequest;

    @GetMapping
    public EntityModel<RegistrationRequest> getRegistrationForm() {
        Pair<String, String> pair = RandomData.randomFullNameAndEmail("betting.com");

        // pair = (full name, email); the record is (operatorId, email, name, jurisdiction)
        RegistrationRequest registrationRequest = new RegistrationRequest(
                UUID.randomUUID(),
                pair.getSecond(),
                pair.getFirst(),
                Jurisdiction.SE
        );

        Link self = linkTo(methodOn(getClass())
                .getRegistrationForm())
                .withSelfRel();

        // Built rather than derived with afford(..), which would advertise every component of the
        // request record as read-only, see WritablePayloadMetadata
        Link create = Affordances.of(linkTo(methodOn(getClass())
                        .registerCustomer(null, null))
                        .withRel(LinkRelations.REGISTRATION_REL)
                        .withTitle("Submit this form to register customer"))
                .afford(HttpMethod.POST)
                .withName("registerCustomer")
                .withInput(WritablePayloadMetadata.of(RegistrationRequest.class))
                .withInputMediaType(MediaType.APPLICATION_JSON)
                .toLink();

        // The state of the form is the request to submit, so it is described by the request schema
        return EntityModel.of(registrationRequest, self, create,
                ProfileController.describedBy(ProfileController.REGISTRATION_REQUEST));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public HttpEntity<CustomerModel> registerCustomer(
            @RequestHeader(WebConstants.HEADER_IDEMPOTENCY_KEY) String key,
            @Valid @RequestBody RegistrationRequest registrationRequest) {

        // Keys are scoped to the authenticated principal so that clients choosing the same key
        // never collide. Method and path are part of the request fingerprint.

        String scope = httpRequest.getUserPrincipal() != null
                ? httpRequest.getUserPrincipal().getName()
                : WebConstants.ANONYMOUS_SCOPE;

        IdempotencyResult<CustomerModel> result = idempotencyService.executeTransactionally(
                new IdempotencyRequest(scope, key,
                        httpRequest.getMethod(), httpRequest.getRequestURI(), registrationRequest),
                UUID.randomUUID(),
                customerId -> registrationService.registerCustomer(customerId, registrationRequest),
                this::findCustomerModel
        );

        CustomerModel model = result.resource();

        return ResponseEntity
                .created(model.getRequiredLink(IanaLinkRelations.SELF).toUri())
                .header(WebConstants.HEADER_IDEMPOTENCY_REPLAYED, Boolean.toString(result.replayed()))
                .body(model);
    }
}
