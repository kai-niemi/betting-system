package se.cloudneutral.betting.wallet.web;

import org.springframework.hateoas.Link;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(path = "/")
public class IndexController {

    @GetMapping
    public EmptyModel index() {
        return new EmptyModel()
                .add(linkTo(methodOn(getClass())
                        .index())
                        .withSelfRel())
                .add(linkTo(methodOn(OperatorAccountController.class)
                        .findOperatorAccounts(null))
                        .withRel(LinkRelations.OPERATORS_REL)
                        .withTitle("Operator account collection resource"))
                .add(linkTo(methodOn(CustomerAccountController.class)
                        .findCustomerAccounts(null))
                        .withRel(LinkRelations.CUSTOMERS_REL)
                        .withTitle("Customer account collection resource"))
                .add(Link.of(ServletUriComponentsBuilder.fromCurrentContextPath()
                                .pathSegment("actuator")
                                .buildAndExpand()
                                .toUriString())
                        .withRel(LinkRelations.ACTUATORS)
                        .withTitle("Spring boot actuators"));
    }
}
