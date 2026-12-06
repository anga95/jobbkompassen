package se.andreas.jobbkompassen.presentation;

import se.andreas.jobbkompassen.model.JobAssessment;
import se.andreas.jobbkompassen.model.RequirementAssessment;
import se.andreas.jobbkompassen.model.RequirementStatus;

import java.util.List;

public class AssessmentPrinter {

    public static void print(JobAssessment assessment, boolean dreamJob) {
        printDetails("OBLIGATORISKA KRAV", assessment.mandatory());
        printDetails("MERITERANDE", assessment.desirable());

        var mandatory = assessment.mandatory();
        var desirable = assessment.desirable();

        long fulfilled = countStatus(assessment.mandatory(), RequirementStatus.FULFILLED);
        long missing = countStatus(assessment.mandatory(), RequirementStatus.NOT_FULFILLED);
        long unknown = countStatus(assessment.mandatory(), RequirementStatus.UNKNOWN);
        long desirableFulfilled = countStatus(assessment.desirable(), RequirementStatus.FULFILLED);

        System.out.println("\nKORT SAMMANFATTNING:");

        System.out.printf(
                "Obligatoriska krav: %d uppfyllt, %d ej uppfyllda, %d behöver klargöras.%n",
                fulfilled, missing, unknown
        );

        System.out.printf(
                "Meriter: %d av %d uppfyllda.%n",
                countStatus(desirable, RequirementStatus.FULFILLED),
                desirable.size()
        );

        if (missing > 0) {
            System.out.println("Krav som bedömts som ej uppfyllda:");

            mandatory.stream()
                    .filter(item -> RequirementStatus.NOT_FULFILLED.equals(item.status()))
                    .forEach(item ->
                            System.out.println("- " + item.requirement())
                    );
        }
        if (dreamJob) {
            System.out.println(
                    "DRÖMJOBB: Sök enligt ditt val, "
                            + "även om krav eller meriter saknas."
            );
        } else if (missing > 0) {
            System.out.println(
                    "Granska kravluckorna innan du bestämmer dig för att söka."
            );
        } else if (unknown > 0) {
            System.out.println(
                    "Inga kända kravluckor, men okända uppgifter behöver granskas."
            );
        } else {
            System.out.println(
                    "Alla extraherade obligatoriska krav bedöms som uppfyllda."
            );
        }
    }

    private static long countStatus(
            List<RequirementAssessment> items,
            RequirementStatus status
    ) {
        return items.stream()
                .filter(item -> item.status() == status)
                .count();
    }

    private static void printDetails(String title, List<RequirementAssessment> items) {
        System.out.println("\n" + title);

        for (var item : items) {
            System.out.printf(
                    "[%s] %s%n  %s%n%n",
                    item.status().label(),
                    item.requirement(),
                    item.support()
            );
        }
    }
}
