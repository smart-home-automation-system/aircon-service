package cloud.cholewa.aircon.rule;

import cloud.cholewa.aircon.api.model.AirconRule;
import cloud.cholewa.aircon.rule.RuleEvaluator.Action;
import cloud.cholewa.aircon.rule.RuleEvaluator.Heating;
import cloud.cholewa.aircon.rule.RuleEvaluator.History;
import cloud.cholewa.aircon.state.ChangeSource;
import cloud.cholewa.aircon.state.StateStore.Change;
import cloud.cholewa.aircon.state.UnitState;
import cloud.cholewa.aircon.unit.FanSpeed;
import cloud.cholewa.aircon.unit.Mode;
import cloud.cholewa.aircon.unit.UnitStatus;
import cloud.cholewa.aircon.window.HoldOutcome;
import cloud.cholewa.aircon.window.WindowHold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class RuleEvaluatorTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 7, 15, 15, 0);
    private static final RuleProperties TIMING = new RuleProperties(Duration.ofMinutes(30), Duration.ofHours(3),
        Duration.ofMinutes(30), Duration.ofMinutes(10));
    private static final AirconRule SANCTUM = rule(true);

    @Test
    void should_cool_a_room_above_the_threshold() {
        assertThat(decide(off(), 25.5, null, false)).isEqualTo(Action.COOL);
        assertThat(decide(on(Mode.HEAT), 25.5, null, false)).as("heating").isEqualTo(Action.COOL);
    }

    @Test
    void should_leave_a_room_at_the_threshold_or_a_unit_cooling_already() {
        assertThat(decide(off(), 25.0, null, false)).isEqualTo(Action.NONE);
        assertThat(decide(on(Mode.COOL), 27.0, null, false)).isEqualTo(Action.NONE);
    }

    //cooling at a target above the threshold never keeps the room below it
    @Test
    void should_lower_a_cooling_target_above_the_threshold() {
        final UnitState coolingAt26 = new UnitState(new UnitStatus(true, Mode.COOL, 26, 15, FanSpeed.AUTO, 0, 0, false,
            false, false, true, null), true, NOW, null);

        assertThat(decide(coolingAt26, 26.5, new Change(ChangeSource.REMOTE, NOW.minusHours(1)), false))
            .isEqualTo(Action.COOL);
    }

    @Test
    void should_switch_off_below_the_hysteresis_a_unit_the_rule_switched_on() {
        assertThat(decide(on(Mode.COOL), 23.9, ruleChange(), false)).isEqualTo(Action.OFF);
        assertThat(decide(on(Mode.COOL), 24.0, ruleChange(), false)).as("at the edge").isEqualTo(Action.NONE);
    }

    //a unit a person switched on is never switched off by the rule
    @Test
    void should_not_switch_off_a_unit_the_rule_did_not_switch_on() {
        assertThat(decide(on(Mode.COOL), 20.0, new Change(ChangeSource.REMOTE, NOW.minusHours(2)), false))
            .isEqualTo(Action.NONE);
        assertThat(decide(on(Mode.COOL), 20.0, null, false)).isEqualTo(Action.NONE);
    }

    //safety-service at a fire alarm holds the rule off as a person does (HAS-467, owner 2026-11-22)
    @ParameterizedTest
    @EnumSource(value = ChangeSource.class, names = {"REMOTE", "DASHBOARD", "SAFETY"})
    void should_hold_off_within_thirty_minutes_of_a_change_of_a_person(final ChangeSource person) {
        assertThat(decide(off(), 27.0, new Change(person, NOW.minusMinutes(29)), false)).isEqualTo(Action.NONE);
        assertThat(decide(off(), 27.0, new Change(person, NOW.minusMinutes(31)), false)).isEqualTo(Action.COOL);
    }

    //the empty house, the window and a lost grid are no person
    @ParameterizedTest
    @EnumSource(value = ChangeSource.class, names = {"EMPTY_HOUSE", "WINDOW", "GRID_OUTAGE", "MINIMUM_RESTORED",
        "FIRST_READ"})
    void should_not_hold_off_for_a_change_of_the_service(final ChangeSource source) {
        assertThat(decide(off(), 27.0, new Change(source, NOW.minusMinutes(1)), false)).isEqualTo(Action.COOL);
    }

    @Test
    void should_never_decide_without_a_reading_or_a_unit_answering() {
        assertThat(decide(off(), null, null, false)).isEqualTo(Action.NONE);
        assertThat(RuleEvaluator.decide(SANCTUM, null, 27.0, null, UNKNOWN, false, NOW, TIMING)).isEqualTo(Action.NONE);
        assertThat(RuleEvaluator.decide(SANCTUM, new UnitState(COOLING_OFF, false, NOW, NOW), 27.0, null, UNKNOWN,
            false, NOW, TIMING)).isEqualTo(Action.NONE);
        assertThat(RuleEvaluator.decide(SANCTUM, new UnitState(null, false, null, NOW), 27.0, null, UNKNOWN, false, NOW,
            TIMING)).isEqualTo(Action.NONE);
    }

    @Test
    void should_not_cool_while_something_holds_the_unit_off() {
        assertThat(decide(off(), 27.0, null, true)).isEqualTo(Action.NONE);
        assertThat(decide(on(Mode.COOL), 20.0, ruleChange(), true)).as("the off still goes").isEqualTo(Action.OFF);
    }

    @Test
    void should_do_nothing_for_a_rule_that_is_off() {
        assertThat(RuleEvaluator.decide(rule(false), new UnitState(COOLING_OFF, true, NOW, null), 27.0, null, UNKNOWN,
            false, NOW, TIMING)).isEqualTo(Action.NONE);
    }

    //keep below switches off only a unit it switched on to cool - never the heating of the schedule (HAS-387)
    @Test
    void should_not_switch_off_a_unit_the_rule_heats() {
        assertThat(decide(on(Mode.HEAT), 20.0, ruleChange(), false)).isEqualTo(Action.NONE);
    }

    //HAS-387, the frost protection: sanctum more than a degree below the 9 C of its schedule - heating, no target sent
    @Test
    void should_heat_a_room_more_than_a_degree_below_its_schedule() {
        assertThat(heat(off(), 7.9, NINE, null, false)).isEqualTo(Action.HEAT);
        assertThat(heat(off(), 8.0, NINE, null, false)).as("at the edge").isEqualTo(Action.NONE);
        assertThat(heat(on(Mode.COOL), 7.0, NINE, null, false)).as("cooling").isEqualTo(Action.HEAT);
    }

    //a unit heating already - whoever switched it on, at whatever target - is left alone
    @Test
    void should_leave_a_unit_heating_already() {
        assertThat(heat(heating(21), 5.0, NINE, null, false)).isEqualTo(Action.NONE);
        assertThat(heat(heating(16), 5.0, NINE, ruleChange(), false)).isEqualTo(Action.NONE);
    }

    //the schedule reached: off the heating the rule switched on - not before it ran 30 minutes
    @Test
    void should_switch_off_its_heating_at_the_schedule_after_thirty_minutes() {
        assertThat(heat(heating(21), 9.0, NINE, changeAgo(ChangeSource.RULE, 31), false)).isEqualTo(Action.STOP_HEATING);
        assertThat(heat(heating(21), 12.0, NINE, changeAgo(ChangeSource.RULE, 30), false)).as("30 min exactly")
            .isEqualTo(Action.STOP_HEATING);
        assertThat(heat(heating(21), 12.0, NINE, changeAgo(ChangeSource.RULE, 29), false)).as("still the minimum run")
            .isEqualTo(Action.NONE);
        assertThat(heat(heating(21), 8.9, NINE, changeAgo(ChangeSource.RULE, 60), false)).as("below the schedule")
            .isEqualTo(Action.NONE);
    }

    @Test
    void should_switch_off_its_heating_when_no_schedule_covers_the_room() {
        assertThat(heat(heating(21), 5.0, NO_SCHEDULE, ruleChange(), false)).isEqualTo(Action.STOP_HEATING);
        assertThat(heat(heating(21), null, NO_SCHEDULE, ruleChange(), false)).as("no reading needed")
            .isEqualTo(Action.STOP_HEATING);
        assertThat(heat(heating(21), 5.0, NO_SCHEDULE, changeAgo(ChangeSource.RULE, 10), false)).as("the minimum run")
            .isEqualTo(Action.NONE);
        assertThat(heat(off(), 5.0, NO_SCHEDULE, null, false)).as("nothing to heat by").isEqualTo(Action.NONE);
    }

    //a unit the rule switched off rests 10 minutes before the rule heats it again
    @Test
    void should_rest_a_unit_it_switched_off_for_ten_minutes() {
        assertThat(heat(off(), 7.0, NINE, changeAgo(ChangeSource.RULE, 9), false)).isEqualTo(Action.NONE);
        assertThat(heat(off(), 7.0, NINE, changeAgo(ChangeSource.RULE, 10), false)).isEqualTo(Action.HEAT);
        assertThat(heat(off(), 7.0, NINE, changeAgo(ChangeSource.WINDOW, 1), false)).as("not an off of the rule")
            .isEqualTo(Action.HEAT);
    }

    //HAS-587: a heating or a cooling the rule switched on, stopped by a window and set back, is still the rule's - the
    //schedule reached or the room below the hysteresis switches it off, or it would run on after its room got there
    @Test
    void should_switch_off_what_it_switched_on_and_the_window_set_back() {
        assertThat(restoredHeat(ChangeSource.RULE, 60)).isEqualTo(Action.STOP_HEATING);
        assertThat(restoredCool(ChangeSource.RULE)).as("the cooling as well").isEqualTo(Action.OFF);
    }

    //HAS-587, seen on 2026-12-05: sanctum heated from the dashboard, stopped by the door, set back by its close -
    //neither heat by schedule nor keep below switches off what a person switched on, also long after the person hold
    @ParameterizedTest
    @EnumSource(value = ChangeSource.class, names = {"REMOTE", "DASHBOARD", "SAFETY", "MINIMUM_RESTORED"})
    void should_not_switch_off_what_a_person_switched_on_and_the_window_set_back(final ChangeSource person) {
        assertThat(restoredHeat(person, 31)).isEqualTo(Action.NONE);
        assertThat(restoredHeat(person, 600)).isEqualTo(Action.NONE);
        assertThat(restoredCool(person)).as("keep below").isEqualTo(Action.NONE);
    }

    //HAS-587, edge 2: a unit whose last change was its first read (or not known - the window keeps first-read then) is
    //nobody's: the rule does not switch it off after the restore
    @Test
    void should_not_switch_off_what_nobody_known_switched_on_and_the_window_set_back() {
        assertThat(restoredHeat(ChangeSource.FIRST_READ, 60)).isEqualTo(Action.NONE);
        assertThat(restoredCool(ChangeSource.FIRST_READ)).isEqualTo(Action.NONE);
    }

    //HAS-587, edge 3: a stop kept before V11 has no source - read as the rule's, as before; so is a restore whose stop
    //is no longer kept (deleted after 90 days)
    @Test
    void should_take_a_restore_without_a_kept_source_as_the_rules() {
        assertThat(heatWith(heating(21), 9.5, NINE, new History(changeAgo(ChangeSource.WINDOW, 60), restored(null))))
            .isEqualTo(Action.STOP_HEATING);
        assertThat(heat(heating(21), 9.5, NINE, changeAgo(ChangeSource.WINDOW, 60), false)).as("no stop kept")
            .isEqualTo(Action.STOP_HEATING);
        assertThat(decide(on(Mode.COOL), 23.0, changeAgo(ChangeSource.WINDOW, 60), false)).as("no stop kept, cooling")
            .isEqualTo(Action.OFF);
    }

    //HAS-587, edge 4: a change of a person after the restore makes the unit theirs as today - held for manualHold, then
    //never switched off by the rule, whoever had it before the stop
    @Test
    void should_leave_a_unit_a_person_changed_after_the_restore() {
        final WindowHold ofTheRule = restored(ChangeSource.RULE);
        assertThat(heatWith(heating(21), 9.5, NINE, new History(changeAgo(ChangeSource.REMOTE, 10), ofTheRule)))
            .isEqualTo(Action.NONE);
        assertThat(heatWith(heating(21), 9.5, NINE, new History(changeAgo(ChangeSource.DASHBOARD, 120), ofTheRule)))
            .isEqualTo(Action.NONE);
    }

    //the minimum run of the heating counts from the restore; the off of the window is not a rest after the rule
    @Test
    void should_count_the_minimum_run_from_the_restore() {
        assertThat(restoredHeat(ChangeSource.RULE, 29)).isEqualTo(Action.NONE);
        final History restore = new History(changeAgo(ChangeSource.WINDOW, 1), restored(ChangeSource.RULE));
        assertThat(heatWith(off(), 7.0, NINE, restore))
            .isEqualTo(Action.HEAT);
    }

    @Test
    void should_tell_who_has_the_unit() {
        assertThat(RuleEvaluator.owner(UNKNOWN)).isNull();
        assertThat(RuleEvaluator.owner(new History(ruleChange(), restored(ChangeSource.DASHBOARD))))
            .as("not a restore: its own source").isEqualTo(ChangeSource.RULE);
        assertThat(RuleEvaluator.owner(new History(changeAgo(ChangeSource.WINDOW, 5), restored(ChangeSource.REMOTE))))
            .isEqualTo(ChangeSource.REMOTE);
        assertThat(RuleEvaluator.owner(new History(changeAgo(ChangeSource.WINDOW, 5), null)))
            .isEqualTo(ChangeSource.RULE);
    }

    //the comfort the owner switches on by hand is never switched off - also after the 30 minutes of the person hold
    @Test
    void should_not_switch_off_a_heating_it_did_not_switch_on() {
        assertThat(heat(heating(21), 20.0, NINE, changeAgo(ChangeSource.REMOTE, 120), false)).isEqualTo(Action.NONE);
        assertThat(heat(heating(21), 20.0, NINE, changeAgo(ChangeSource.DASHBOARD, 120), false)).isEqualTo(Action.NONE);
        assertThat(heat(heating(21), 20.0, NINE, null, false)).as("not known").isEqualTo(Action.NONE);
        assertThat(heat(on(Mode.COOL), 20.0, NINE, ruleChange(), false))
            .as("cooling: the off of keep below").isEqualTo(Action.OFF);
    }

    //no reading of the room, or heating-service not read: nothing
    @Test
    void should_never_act_without_a_reading_or_a_schedule_known() {
        assertThat(heat(off(), null, NINE, null, false)).isEqualTo(Action.NONE);
        assertThat(heat(heating(21), null, NINE, ruleChange(), false)).isEqualTo(Action.NONE);
        assertThat(heat(off(), 5.0, null, null, false)).isEqualTo(Action.NONE);
        assertThat(heat(heating(21), 12.0, null, ruleChange(), false)).isEqualTo(Action.NONE);
    }

    @Test
    void should_not_heat_while_something_holds_the_unit_off() {
        assertThat(heat(off(), 5.0, NINE, null, true)).isEqualTo(Action.NONE);
        assertThat(heat(heating(21), 9.0, NINE, ruleChange(), true)).as("the off still goes")
            .isEqualTo(Action.STOP_HEATING);
    }

    //a unit a person switched off is protected again once the 30 minutes of the hold are over
    @Test
    void should_not_heat_within_thirty_minutes_of_a_change_of_a_person() {
        assertThat(heat(off(), 7.0, NINE, changeAgo(ChangeSource.REMOTE, 29), false)).isEqualTo(Action.NONE);
        assertThat(heat(off(), 7.0, NINE, changeAgo(ChangeSource.REMOTE, 31), false)).isEqualTo(Action.HEAT);
    }

    //keep below wins: the room above its threshold is cooled, never heated - also with a schedule above it
    @Test
    void should_let_keep_below_win() {
        final Heating above = new Heating(27.0);
        assertThat(heat(off(), 25.5, above, null, false)).isEqualTo(Action.COOL);
        assertThat(heat(on(Mode.COOL), 25.5, above, null, false)).as("cooling already").isEqualTo(Action.NONE);
        assertThat(heat(off(), 25.5, above, null, true)).as("held off").isEqualTo(Action.NONE);
        assertThat(heat(off(), 24.5, above, null, false)).as("below the threshold").isEqualTo(Action.HEAT);
    }

    @Test
    void should_not_heat_by_a_rule_that_does_not() {
        assertThat(RuleEvaluator.decide(SANCTUM, off(), 5.0, NINE, UNKNOWN, false, NOW, TIMING)).isEqualTo(Action.NONE);
    }

    private static final UnitStatus COOLING_OFF = status(false, Mode.COOL);
    private static final AirconRule HEATING = new AirconRule(144, new AirconRule.KeepBelow(true, new BigDecimal("25.0"),
        new BigDecimal("1.0"), 22), new AirconRule.HeatBySchedule(true), NOW);
    private static final Heating NINE = new Heating(9.0);
    private static final Heating NO_SCHEDULE = new Heating(null);
    private static final History UNKNOWN = new History(null, null);

    private static Action heat(final UnitState unit, final Double room, final Heating heating, final Change change,
                               final boolean heldOff) {
        return heatWith(unit, room, heating, new History(change, null), heldOff);
    }

    private static Action heatWith(final UnitState unit, final Double room, final Heating heating,
                                   final History history) {
        return heatWith(unit, room, heating, history, false);
    }

    private static Action heatWith(final UnitState unit, final Double room, final Heating heating,
                                   final History history, final boolean heldOff) {
        return RuleEvaluator.decide(HEATING, unit, room, heating, history, heldOff, NOW, TIMING);
    }

    //sanctum at 12 C, above the 9 C of its schedule, heating at 21 C as the window set it back minutesAgo
    private static Action restoredHeat(final ChangeSource before, final int minutesAgo) {
        return heatWith(heating(21), 12.0, NINE,
            new History(changeAgo(ChangeSource.WINDOW, minutesAgo), restored(before)));
    }

    //the room at 23 C, below the 25 C of keep below minus its hysteresis, cooling as the window set it back an hour ago
    private static Action restoredCool(final ChangeSource before) {
        return RuleEvaluator.decide(SANCTUM, on(Mode.COOL), 23.0, null,
            new History(changeAgo(ChangeSource.WINDOW, 60), restored(before)), false, NOW, TIMING);
    }

    //a stop of unit 144 set back, which kept who had the unit before it
    private static WindowHold restored(final ChangeSource before) {
        return new WindowHold(7L, 144, NOW.minusMinutes(90), NOW.minusMinutes(80), status(true, Mode.HEAT), before,
            NOW.minusMinutes(60), HoldOutcome.RESTORED);
    }

    private static Change changeAgo(final ChangeSource source, final int minutes) {
        return new Change(source, NOW.minusMinutes(minutes));
    }

    private static UnitState heating(final int target) {
        return new UnitState(new UnitStatus(true, Mode.HEAT, target, 15, FanSpeed.AUTO, 0, 0, false, false, false, true,
            null), true, NOW, null);
    }

    private static Action decide(final UnitState unit, final Double room, final Change change, final boolean heldOff) {
        return RuleEvaluator.decide(SANCTUM, unit, room, null, new History(change, null), heldOff, NOW, TIMING);
    }

    private static Change ruleChange() {
        return new Change(ChangeSource.RULE, NOW.minusHours(1));
    }

    private static UnitState off() {
        return new UnitState(status(false, Mode.HEAT), true, NOW, null);
    }

    private static UnitState on(final Mode mode) {
        return new UnitState(status(true, mode), true, NOW, null);
    }

    private static UnitStatus status(final boolean power, final Mode mode) {
        return new UnitStatus(power, mode, 22, 15, FanSpeed.AUTO, 0, 0, false, false, false, true, null);
    }

    private static AirconRule rule(final boolean enabled) {
        return new AirconRule(144, new AirconRule.KeepBelow(enabled, new BigDecimal("25.0"), new BigDecimal("1.0"), 22),
            new AirconRule.HeatBySchedule(false), NOW);
    }
}
