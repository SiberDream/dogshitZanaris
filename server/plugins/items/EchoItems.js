"use strict";

/**
 * Eligibility for Echo equipment effects. A custom season can opt into the effects of both
 * stock seasons without inheriting their other game rules.
 */
const variants = require("../modes/data/league-variants.json");
const DEMONIC_PACTS = 6;
const RAGING_ECHOES = 5;

function equipmentTypes(type) {
  return variants[type]?.echoEquipmentTypes ?? [Number(type)];
}

function equipmentTypesOf(api, player) {
  if (!player) return [];
  const query = { player, league: null, leagueType: null };
  api.emitCustomEvent("league:profile", query);
  return equipmentTypes(query.leagueType ?? query.league);
}

function usesDemonicPactsEquipment(api, player) {
  return equipmentTypesOf(api, player).includes(DEMONIC_PACTS);
}

function usesRagingEchoesEquipment(api, player) {
  return equipmentTypesOf(api, player).includes(RAGING_ECHOES);
}

/** Whether `player` is a Raging Echoes league character (LeagueMode's `league:profile`). */
function inRagingEchoes(api, player) {
  if (!player?.isPlayer?.()) return false;
  const query = { player, league: null };
  api.emitCustomEvent("league:profile", query);
  return Number(query.league) === RAGING_ECHOES;
}

/** Whether `player` is a Grid Master character (`gridmaster:is-playing`). */
function inGridMaster(api, player) {
  if (!player?.isPlayer?.()) return false;
  const query = { player, playing: false };
  api.emitCustomEvent("gridmaster:is-playing", query);
  return query.playing === true;
}

module.exports = { equipmentTypes, usesDemonicPactsEquipment, usesRagingEchoesEquipment, inRagingEchoes, inGridMaster };
