package se.andreas.jobbkompassen.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum RequirementStatus {
    FULFILLED("uppfyllt"),
    UNKNOWN("okänt"),
    NOT_FULFILLED("ej uppfyllt");

    private final String label;

    RequirementStatus(String label) {
        this.label = label;
    }

    @JsonValue
    public String label() {
        return label;
    }

    @JsonCreator
    public static RequirementStatus fromJson(String value) {
        for (var status : values()) {
            if (status.label.equals(value)) {
                return status;
            }
        }

        throw new IllegalArgumentException("Ogiltig kravstatus: " + value);
    }
}
