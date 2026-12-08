package se.cloudneutral.betting.client.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.shell.core.command.annotation.Command;
import org.springframework.shell.core.command.annotation.Option;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.client.hypermedia.Representation;
import se.cloudneutral.betting.client.hypermedia.WalletClient;
import se.cloudneutral.betting.client.support.Table;

@Component
public class WalletCommands extends AbstractShellCommand {
    private final WalletClient walletClient;

    public WalletCommands(WalletClient client) {
        this.walletClient = client;
    }

    @Command(name = {"list", "operator", "accounts"},
            alias = "loa",
            group = CommandGroups.WALLET,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "List wallet operator accounts")
    public String listOperatorAccounts(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of accounts to list") int limit) {
        Representation firstPage = walletClient.follow(walletClient.root(),
                WalletLinkRelations.OPERATOR_COLL_REL);

        List<Representation> operators = new ArrayList<>();
        Optional<Representation> page = Optional.of(firstPage);
        while (page.isPresent() && operators.size() < limit) {
            page.get().embedded(WalletLinkRelations.OPERATOR_COLL_REL).stream()
                    .limit(limit - operators.size())
                    .forEach(operators::add);
            page = walletClient.followIfPresent(page.get(), CustomerLinkRelations.NEXT);
        }

        Table table = new Table("Name", "Balance", "Currency", "Jurisdiction", "Modified");
        operators.forEach(customer -> table.addRow(
                customer.get("name").asString(),
                customer.get("balance").get("amount").asString(),
                customer.get("balance").get("currency").asString(),
                customer.get("jurisdiction").asString(),
                customer.get("lastModifiedAt").asString()
        ));

        return String.join(System.lineSeparator(),
                "%n%d of %d accounts".formatted(operators.size(),
                        firstPage.get("page").path("totalElements").asLong(operators.size())),
                "", table.render());
    }

    @Command(name = {"list", "customer", "accounts"},
            alias = "lca",
            group = CommandGroups.WALLET,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "List wallet customer accounts")
    public String listCustomerAccounts(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of accounts to list") int limit) {
        Representation firstPage = walletClient.follow(walletClient.root(),
                WalletLinkRelations.CUSTOMER_COLL_REL);

        List<Representation> customers = new ArrayList<>();
        Optional<Representation> page = Optional.of(firstPage);
        while (page.isPresent() && customers.size() < limit) {
            page.get().embedded(WalletLinkRelations.CUSTOMER_COLL_REL).stream()
                    .limit(limit - customers.size())
                    .forEach(customers::add);
            page = walletClient.followIfPresent(page.get(), CustomerLinkRelations.NEXT);
        }

        Table table = new Table("Name", "Balance", "Currency", "Jurisdiction", "Modified");
        customers.forEach(customer -> table.addRow(
                customer.get("name").asString(),
                customer.get("balance").get("amount").asString(),
                customer.get("balance").get("currency").asString(),
                customer.get("jurisdiction").asString(),
                customer.get("lastModifiedAt").asString()
        ));

        return String.join(System.lineSeparator(),
                "%n%d of %d accounts".formatted(customers.size(),
                        firstPage.get("page").path("totalElements").asLong(customers.size())),
                "", table.render());
    }

}

