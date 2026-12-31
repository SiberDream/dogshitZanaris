"use strict";

const Mode = require("../league/Common.LeagueMode");
const { TYPE } = require("../league/PrestigeState.LeagueMode");
const capstones = require("../data/league-x-area-capstones.json");

const ATTRIBUTE = "league-x:permanent-areas";
// Keep the saved key so existing streak counts become qualifying clear counts.
const PROGRESS_ATTRIBUTE = "league-x:area-capstone-streaks";
// An early worktree build awarded Misthalin credit. Preserve choices already earned.
const LEGACY_MISTHALIN = 1;
const EMPTY = Object.freeze({ completed: Object.freeze([]), unlocked: Object.freeze([]) });

function validAreas(ids, legacy = false) {
  return Array.isArray(ids) && new Set(ids).size === ids.length &&
    ids.every(id => Number.isInteger(id) && (Object.hasOwn(capstones, id) || legacy && id === LEGACY_MISTHALIN));
}

function state(player) {
  if (Mode.leagueTypeOf(player) !== TYPE) return EMPTY;
  const saved = player.getAttribute(ATTRIBUTE);
  if (saved == null) return EMPTY;
  if (!validAreas(saved.completed, true) || !validAreas(saved.unlocked) ||
      saved.unlocked.length > saved.completed.length) return null;
  return saved;
}

function choices(record) {
  return record.completed.length - record.unlocked.length;
}

module.exports = { ATTRIBUTE, PROGRESS_ATTRIBUTE, capstones, state, choices };
