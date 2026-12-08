package se.cloudneutral.betting.api.http;

import java.util.UUID;

/**
 * DTO representing the state of a customer registration journey (Saga).
 */
public class RegistrationJourney extends AbstractJourney {
    private UUID operatorId;

    private String email;

    private String name;

    public UUID getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(UUID operatorId) {
        this.operatorId = operatorId;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    @Override
    public String toString() {
        return "Registration{" +
               "operatorId=" + operatorId +
               ", email='" + email + '\'' +
               ", name='" + name + '\'' +
               "} " + super.toString();
    }
}
