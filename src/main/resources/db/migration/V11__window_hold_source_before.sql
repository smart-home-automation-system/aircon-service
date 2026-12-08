-- Who had a unit before the window stopped it (HAS-587): the source of the last change of the unit when the stop was
-- decided, in the words of aircon_state_change - so that the closed window sets the unit back to whoever had it: a unit
-- the rule switched on is the rule's again, one a person switched on stays the person's. Kept in the row, not in memory,
-- so that it survives a restart between the stop and the next pass of the rules. Never 'window': a second stop of a unit
-- the window set back carries on the source of the stop before. first-read also when the last change was not known
-- (nobody's). NULL in the rows written before this migration (or by an older release): read as the rule's, as before
ALTER TABLE aircon_window_hold
    ADD COLUMN source_before VARCHAR(20)
        CONSTRAINT aircon_window_hold_source_before
            CHECK (source_before IN ('first-read', 'remote', 'dashboard', 'rule', 'empty-house', 'grid-outage',
                                     'minimum-restored', 'safety'));
