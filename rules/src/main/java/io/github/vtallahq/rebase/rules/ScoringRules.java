package io.github.vtallahq.rebase.rules;

/**
 * Points for deciding which local time a UTC value stood for. The scale is log2 odds: 3 points
 * means "8 to 1". The numbers are hand-set judgements, not fitted to data; see rules/README.md.
 *
 * @param writerPoints given to a meaning when the writer's tzdata history points to it alone
 * @param maxPatternPoints cap on points from the customer's other bookings
 * @param decisionMargin lead over the runner-up needed to act; anything less goes to a person
 * @param minZoneBookings bookings with an explicit zone, all in the same one, needed before a
 *     customer's zone is trusted in a region that spans several
 */
public record ScoringRules(
    double writerPoints, double maxPatternPoints, double decisionMargin, int minZoneBookings) {
  public static final ScoringRules DEFAULT = new ScoringRules(5, 4, 3, 3);

  public ScoringRules {
    if (!(decisionMargin > 0) || minZoneBookings < 1) {
      throw new IllegalArgumentException("Thresholds must be positive");
    }
  }

  /** 0 for no matching bookings, 1.6 for one, 3.2 for four, then up to the cap. */
  double patternPoints(int matches) {
    return Math.min(maxPatternPoints, Math.log((matches + 0.5) / 0.5) / Math.log(2));
  }
}
