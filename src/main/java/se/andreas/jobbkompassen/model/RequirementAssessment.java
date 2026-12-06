package se.andreas.jobbkompassen.model;

public record RequirementAssessment(
    String requirement,
    RequirementStatus status,
    String support
) { }
