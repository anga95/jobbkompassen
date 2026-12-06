package se.andreas.jobbkompassen.model;

import java.util.List;

public record JobRequirements(
    List<String> mandatory,
    List<String> desirable,
    String location,
    String remoteWork
) { }
