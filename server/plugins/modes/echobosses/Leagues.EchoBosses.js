"use strict";

/**
 * Which leagues an Echo boss belongs to: data/league-echo-orbs.json's `leagues` (Raging Echoes 5
 * and Demonic Pacts 6) narrowed by an orb's own `leagues` (Amoxliatl is Demonic Pacts' Varlamore
 * Echo; Raging Echoes' is Sol Heredit's). A custom season can opt into individual encounters.
 */
const data = require("../data/league-echo-orbs.json");
const variants = require("../data/league-variants.json");
const League = require("../league/Common.LeagueMode");

/** The stock season whose encounter and loot this character's season uses for a boss. */
function sourceIn(type, boss) {
  const source = variants[type]?.echoBosses?.[boss]?.sourceType ?? type;
  const orb = data.orbs[boss];
  return orb && data.leagues.includes(source) && (orb.leagues ?? data.leagues).includes(source) ? source : null;
}

/** The orb row of `boss` for a league type, or null when that league has no such Echo. */
function orbIn(type, boss) {
  return sourceIn(type, boss) === null ? null : data.orbs[boss];
}

/** Equipment source seasons for this boss, in precedence order for items common to both. */
function rewardSources(type, boss) {
  const source = sourceIn(type, boss);
  if (source === null) return [];
  return (variants[type]?.echoEquipmentTypes ?? [source]).filter((season) => orbIn(season, boss));
}

/** Custom seasons can require a region pick even when the source league starts there. */
function orbFor(api, player, boss) {
  const type = League.leagueTypeOf(player);
  const orb = orbIn(type, boss);
  if (!orb) return null;
  const region = variants[type]?.echoBosses?.[boss]?.region;
  if (region === undefined) return orb;
  const query = { player, unlocked: [] };
  api.emitCustomEvent("league:areas", query);
  return query.unlocked.includes(region) ? orb : null;
}

/** Whether a league type has Echo bosses at all. */
function hasEchoes(type) {
  return data.leagues.includes(type) || Object.keys(variants[type]?.echoBosses ?? {}).some((boss) => orbIn(type, boss));
}

/** Whether this season opts into the source league's Echo weakness values. */
function usesEchoWeakness(type, boss) {
  const source = sourceIn(type, boss);
  return source !== null && variants[type]?.echoWeaknessSourceType === source;
}

module.exports = { orbIn, orbFor, hasEchoes, sourceIn, rewardSources, usesEchoWeakness };
