package se.cloudneutral.betting.wallet.domain;

import java.util.EnumSet;
import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Account types of the chart of accounts. Operators have {@link #EXPENSE} accounts (balances may go
 * negative) and customers have {@link #LIABILITY} accounts (balances must stay non-negative), as the
 * README describes. Whether a balance may go negative is decided by {@code allowNegative}, not by type.
 */
public enum AccountType {
    EXPENSE("E"), ASSET("A"), REVENUE("R"), LIABILITY("L");

    private String code;

    AccountType(String code) {
        this.code = code;
    }

    public static AccountType of(String code) {
        for (AccountType accountType : EnumSet.allOf(AccountType.class)) {
            if (accountType.code.equals(code)) {
                return accountType;
            }
        }
        throw new IllegalArgumentException("No such type: " + code);
    }

    public String getCode() {
        return code;
    }

    @JsonValue
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
