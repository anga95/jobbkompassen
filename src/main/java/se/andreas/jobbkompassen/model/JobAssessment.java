package se.andreas.jobbkompassen.model;

import java.util.List;

public record JobAssessment(
        List<RequirementAssessment> mandatory,
        List<RequirementAssessment> desirable
) { }
