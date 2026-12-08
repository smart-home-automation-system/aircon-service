package cloud.cholewa.aircon.rule;

import cloud.cholewa.aircon.api.model.AirconRule;
import cloud.cholewa.aircon.state.ChangeSource;
import cloud.cholewa.aircon.state.StateStore.Change;
import cloud.cholewa.aircon.state.UnitState;
import cloud.cholewa.aircon.unit.Mode;
import cloud.cholewa.aircon.window.WindowHold;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.Set;

//What the rule of a unit asks of it this minute (HAS-386, HAS-387) - pure.
//Keep below: the room above the threshold - cool at the target, unless the unit cools already at a target not above the
//threshold (one cooling at 26 C never keeps 25); below the threshold minus the hysteresis - off, but only a unit the rule
//switched on to cool (its last change the rule's, still on in cool - a target the rule lowered makes the unit the
//rule's; a window that set the unit back hands it back to whoever had it before its stop - HAS-587). Needs a reading
//of the room (heating-service, not older than freshFor - the own sensor of a unit reads low, owner 2026-11-07).
//Heat by schedule (HAS-387) is a frost protection, a thermostat on the reading of the room (owner 2026-11-08: the
//comfort is switched on by hand): the room more than FROST_BAND below what the schedule of the room asks for - heat,
//the target of the unit left as it is (the owner keeps 21 C); the room at the schedule - off, but only a unit the rule
//switched on to heat, and not before it ran heatMinRun. No schedule covering the room - the heating of the rule off. A
//unit the rule switched off rests heatMinOff before it heats again. A unit heating already, whoever switched it on, is
//left alone. No reading of the room, or the schedule not known (heating-service not read) - nothing.
//Keep below wins: while it is on and the room is above its threshold, the heating asks for nothing.
//Never: for a unit not answering or not read, within manualHold of a change a person made (the remote, the dashboard),
//nor - for the cooling and the heating - while something else holds the unit off (the grid lost or the load shedding
//on - HAS-526, the window of its room); the offs still go. Independent of who is at home
public final class RuleEvaluator {

    public enum Action { NONE, COOL, OFF, HEAT, STOP_HEATING }

    //what the schedule of the room of a unit asks for now, as heating-service says - null while no schedule covers it
    public record Heating(Double scheduledTemperature) {
    }

    //who changed a unit (HAS-587): its last change (null when not known) and its latest stop by a window (null when it
    //has none) - whose sourceBefore says who had the unit before the window stopped it and set it back
    public record History(Change lastChange, WindowHold latestHold) {
    }

    //the room below the schedule by more than this starts the heating, the schedule reached stops it
    static final BigDecimal FROST_BAND = BigDecimal.ONE;

    //the changes a person makes, and safety-service at a fire alarm (HAS-467, owner 2026-11-22 - this service does not
    //know the alarm episode, so its off holds like a person's): they hold the rule off for manualHold
    private static final Set<ChangeSource> A_PERSON = Set.of(ChangeSource.REMOTE, ChangeSource.DASHBOARD,
        ChangeSource.SAFETY);

    private RuleEvaluator() {
    }

    //roomTemperature null when not known (no reading, or one older than freshFor); heating null when not known (a read of
    //heating-service failed, or the room not in it)
    public static Action decide(final AirconRule rule, final UnitState unit, final Double roomTemperature,
                                final Heating heating, final History history, final boolean heldOff,
                                final LocalDateTime now, final RuleProperties timing) {
        if (unit == null || unit.status() == null || Boolean.FALSE.equals(unit.reachable())
            || personChangedIt(history.lastChange(), now, timing.manualHold())) {
            return Action.NONE;
        }
        final Action keepBelow = keepBelow(rule, unit, roomTemperature, history, heldOff);
        if (keepBelow != Action.NONE || roomAboveTheThreshold(rule, roomTemperature)) {
            return keepBelow;
        }
        return rule.heatBySchedule().enabled()
            ? frostProtection(unit, roomTemperature, heating, history, heldOff, now, timing)
            : Action.NONE;
    }

    private static Action keepBelow(final AirconRule rule, final UnitState unit, final Double roomTemperature,
                                    final History history, final boolean heldOff) {
        if (!rule.keepBelow().enabled() || roomTemperature == null) {
            return Action.NONE;
        }
        final BigDecimal room = BigDecimal.valueOf(roomTemperature);
        final AirconRule.KeepBelow keepBelow = rule.keepBelow();
        if (room.compareTo(keepBelow.threshold()) > 0) {
            return heldOff || coolsBelowTheThreshold(unit, keepBelow) ? Action.NONE : Action.COOL;
        }
        return room.compareTo(keepBelow.threshold().subtract(keepBelow.hysteresis())) < 0
            && switchedOnByTheRule(unit, history, Mode.COOL)
            ? Action.OFF
            : Action.NONE;
    }

    private static Action frostProtection(final UnitState unit, final Double roomTemperature, final Heating heating,
                                          final History history, final boolean heldOff, final LocalDateTime now,
                                          final RuleProperties timing) {
        if (heating == null) {
            return Action.NONE;
        }
        if (heating.scheduledTemperature() == null) {
            return stopsHeating(unit, history, now, timing) ? Action.STOP_HEATING : Action.NONE;
        }
        if (roomTemperature == null) {
            return Action.NONE;
        }
        final BigDecimal room = BigDecimal.valueOf(roomTemperature);
        final BigDecimal scheduled = BigDecimal.valueOf(heating.scheduledTemperature());
        if (room.compareTo(scheduled.subtract(FROST_BAND)) < 0) {
            return heldOff || heats(unit) || restsAfterTheRule(unit, history.lastChange(), now, timing)
                ? Action.NONE
                : Action.HEAT;
        }
        return room.compareTo(scheduled) >= 0 && stopsHeating(unit, history, now, timing)
            ? Action.STOP_HEATING
            : Action.NONE;
    }

    //a heating the rule switched on, run for heatMinRun since
    private static boolean stopsHeating(final UnitState unit, final History history, final LocalDateTime now,
                                        final RuleProperties timing) {
        return switchedOnByTheRule(unit, history, Mode.HEAT)
            && !history.lastChange().at().isAfter(now.minus(timing.heatMinRun()));
    }

    //a unit off, switched off by the rule less than heatMinOff ago
    private static boolean restsAfterTheRule(final UnitState unit, final Change lastChange, final LocalDateTime now,
                                             final RuleProperties timing) {
        return !Boolean.TRUE.equals(unit.status().power())
            && lastChange != null && lastChange.source() == ChangeSource.RULE
            && lastChange.at().isAfter(now.minus(timing.heatMinOff()));
    }

    private static boolean roomAboveTheThreshold(final AirconRule rule, final Double roomTemperature) {
        return rule.keepBelow().enabled() && roomTemperature != null
            && BigDecimal.valueOf(roomTemperature).compareTo(rule.keepBelow().threshold()) > 0;
    }

    private static boolean switchedOnByTheRule(final UnitState unit, final History history, final Mode mode) {
        return Boolean.TRUE.equals(unit.status().power()) && unit.status().mode() == mode
            && owner(history) == ChangeSource.RULE;
    }

    //who has a unit, the rule or not (HAS-587): the source of its last change - but the window setting back what it
    //stopped hands the unit back to whoever had it before the stop, as the latest stop kept it: a heating or a cooling
    //the rule switched on stays the rule's (or it would run on after its room got there), one a person switched on
    //stays the person's, one nobody known switched on (first-read) nobody's. A stop kept before V11, or no stop kept,
    //leaves the unit the rule's, as before. Null when the last change is not known
    static ChangeSource owner(final History history) {
        final Change lastChange = history.lastChange();
        if (lastChange == null) {
            return null;
        }
        if (lastChange.source() != ChangeSource.WINDOW) {
            return lastChange.source();
        }
        return Optional.ofNullable(history.latestHold()).map(WindowHold::sourceBefore).orElse(ChangeSource.RULE);
    }

    private static boolean heats(final UnitState unit) {
        return Boolean.TRUE.equals(unit.status().power()) && unit.status().mode() == Mode.HEAT;
    }

    private static boolean coolsBelowTheThreshold(final UnitState unit, final AirconRule.KeepBelow keepBelow) {
        return Boolean.TRUE.equals(unit.status().power()) && unit.status().mode() == Mode.COOL
            && unit.status().targetTemperature() != null
            && BigDecimal.valueOf(unit.status().targetTemperature()).compareTo(keepBelow.threshold()) <= 0;
    }

    static boolean personChangedIt(final Change lastChange, final LocalDateTime now, final Duration manualHold) {
        return lastChange != null && A_PERSON.contains(lastChange.source())
            && lastChange.at().isAfter(now.minus(manualHold));
    }
}
