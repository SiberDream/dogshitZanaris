"use strict";

const TYPE = 9;
const PROFILE = "league-x";
const ATTRIBUTE = "league-x:prestige";
const GOALS = require("../data/league-x-prestige.json");
const EMPTY = Object.freeze({ count: 0, relics: Object.freeze([]) });

function state(player, season) {
  if (season !== TYPE || player?.getProfile?.() !== PROFILE) return EMPTY;
  const saved = player.getAttribute(ATTRIBUTE);
  if (!saved || !Number.isInteger(saved.count) || saved.count < 1 || saved.count > GOALS.length ||
      !Array.isArray(saved.relics) || saved.relics.length !== saved.count ||
      saved.relics.some(key => typeof key !== "string") || new Set(saved.relics).size !== saved.count) return EMPTY;
  return saved;
}

module.exports = { TYPE, PROFILE, ATTRIBUTE, GOALS, state };
