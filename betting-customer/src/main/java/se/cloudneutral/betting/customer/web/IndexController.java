package se.cloudneutral.betting.customer.web;

import org.springframework.hateoas.Link;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import se.cloudneutral.betting.customer.web.model.EmptyModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(path = "/")
public class IndexController {
    @GetMapping
    public EmptyModel index() {
        return new EmptyModel()
                .add(linkTo(methodOn(IndexController.class)
                        .index())
                        .withSelfRel())
                .add(Link.of(ServletUriComponentsBuilder.fromCurrentContextPath()
                                .pathSegment("actuator")
                                .buildAndExpand()
                                .toUriString())
                        .withRel(LinkRelations.ACTUATORS_REL)
                        .withTitle("Spring boot actuators"))
                .add(linkTo(methodOn(CustomerController.class)
                        .listCustomers(null))
                        .withRel(LinkRelations.CUSTOMER_COLL_REL)
                        .withTitle("Collection of customers"))
                .add(linkTo(methodOn(RegistrationController.class)
                        .getRegistrationForm())
                        .withRel(LinkRelations.REGISTRATION_REL)
                        .withTitle("Customer registration form"));
    }
}
