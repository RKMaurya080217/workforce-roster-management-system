package com.weeklyroster.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Centralized, configurable optimization weights for the Smart Roster Engine
 * and Fairness Evaluator. Smaller penalty values are preferred during minimum-cost
 * candidate scoring.
 */
@Component
@ConfigurationProperties(prefix = "roster.scoring")
public class RosterScoringProperties {

    /** Primary shift preference bonus (strongest negative cost for Rank 0 / date-specific). */
    private double preferenceRank0Bonus = -12000.0;
    private double preferenceRank1Bonus = -7500.0;
    private double preferenceRank2Bonus = -4500.0;
    private double preferenceRank3PlusBonus = -2500.0;

    /** Date-specific override bonus on top of primary preference hierarchy. */
    private double dateSpecificPreferenceBonus = -18000.0;

    /** Recurring weekly pattern preference bonus. */
    private double recurringPreferenceBonus = -14000.0;

    /** Penalty for assigning an employee to a shift type they explicitly want to avoid. */
    private double avoidedShiftPenalty = 16000.0;

    /** Penalty for not assigning an employee's explicitly requested shift on a day they worked instead. */
    private double missedPrimaryPreferencePenalty = 6500.0;

    /** Opportunity-cost penalty when a non-preferring employee takes a shift slot needed by eligible preferrers. */
    private double preferenceOpportunityStealPenalty = 5500.0;

    /** Penalty for scheduling work on an employee's preferred Weekly Off day. */
    private double preferredOffDayMissPenalty = 9500.0;

    /** Continuity bonus for keeping the same shift on consecutive days (must stay weaker than rank-0 preference). */
    private double sameShiftContinuityBonus = -2200.0;

    /** Penalty for changing shift type on consecutive working days. */
    private double avoidableTransitionPenalty = 1800.0;

    /** Rolling multi-week fairness weight for equalizing Night/Evening/Morning/General load across weeks. */
    private double rollingFairnessWeight = 320.0;

    public double getPreferenceRank0Bonus() { return preferenceRank0Bonus; }
    public void setPreferenceRank0Bonus(double preferenceRank0Bonus) { this.preferenceRank0Bonus = preferenceRank0Bonus; }
    public double getPreferenceRank1Bonus() { return preferenceRank1Bonus; }
    public void setPreferenceRank1Bonus(double preferenceRank1Bonus) { this.preferenceRank1Bonus = preferenceRank1Bonus; }
    public double getPreferenceRank2Bonus() { return preferenceRank2Bonus; }
    public void setPreferenceRank2Bonus(double preferenceRank2Bonus) { this.preferenceRank2Bonus = preferenceRank2Bonus; }
    public double getPreferenceRank3PlusBonus() { return preferenceRank3PlusBonus; }
    public void setPreferenceRank3PlusBonus(double preferenceRank3PlusBonus) { this.preferenceRank3PlusBonus = preferenceRank3PlusBonus; }
    public double getDateSpecificPreferenceBonus() { return dateSpecificPreferenceBonus; }
    public void setDateSpecificPreferenceBonus(double dateSpecificPreferenceBonus) { this.dateSpecificPreferenceBonus = dateSpecificPreferenceBonus; }
    public double getRecurringPreferenceBonus() { return recurringPreferenceBonus; }
    public void setRecurringPreferenceBonus(double recurringPreferenceBonus) { this.recurringPreferenceBonus = recurringPreferenceBonus; }
    public double getAvoidedShiftPenalty() { return avoidedShiftPenalty; }
    public void setAvoidedShiftPenalty(double avoidedShiftPenalty) { this.avoidedShiftPenalty = avoidedShiftPenalty; }
    public double getMissedPrimaryPreferencePenalty() { return missedPrimaryPreferencePenalty; }
    public void setMissedPrimaryPreferencePenalty(double missedPrimaryPreferencePenalty) { this.missedPrimaryPreferencePenalty = missedPrimaryPreferencePenalty; }
    public double getPreferenceOpportunityStealPenalty() { return preferenceOpportunityStealPenalty; }
    public void setPreferenceOpportunityStealPenalty(double preferenceOpportunityStealPenalty) { this.preferenceOpportunityStealPenalty = preferenceOpportunityStealPenalty; }
    public double getPreferredOffDayMissPenalty() { return preferredOffDayMissPenalty; }
    public void setPreferredOffDayMissPenalty(double preferredOffDayMissPenalty) { this.preferredOffDayMissPenalty = preferredOffDayMissPenalty; }
    public double getSameShiftContinuityBonus() { return sameShiftContinuityBonus; }
    public void setSameShiftContinuityBonus(double sameShiftContinuityBonus) { this.sameShiftContinuityBonus = sameShiftContinuityBonus; }
    public double getAvoidableTransitionPenalty() { return avoidableTransitionPenalty; }
    public void setAvoidableTransitionPenalty(double avoidableTransitionPenalty) { this.avoidableTransitionPenalty = avoidableTransitionPenalty; }
    public double getRollingFairnessWeight() { return rollingFairnessWeight; }
    public void setRollingFairnessWeight(double rollingFairnessWeight) { this.rollingFairnessWeight = rollingFairnessWeight; }
}
