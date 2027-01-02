/**
 * Shared by the LeagueMode units: the data, which league a player's profile is in, and the
 * league's rates. A league character is the account's separate save a league world logs it
 * into (`player.getProfile() === "league"`, docs/leagues.md); a main character is never in a
 * league, whatever attributes it carries.
 */
const fs = require("fs");
const path = require("path");
const variants = require("../data/league-variants.json");
const Prestige = require("./PrestigeState.LeagueMode");

/** Which league the profile joined, set on its first login. */
const LEAGUE_TYPE_ATTRIBUTE = "league:type";
/** A developer reset reruns the league's new-character setup on the next login. */
const RESET_PENDING_ATTRIBUTE = "league:reset-pending";
const LEAGUE_PROFILE = "league";
const leagueProfiles = new Set([LEAGUE_PROFILE, ...Object.values(variants).map(({ profile }) => profile)]);
/** world.json pluginConfig key naming the league this world runs (4 Trailblazer Reloaded, 5 Raging Echoes); absent on a plain world. */
const LEAGUE_TYPE_CONFIG = "league:type";

let api = null;
let core = null;
let data = null;
/** The one-off task `later` submits, defined once api.core.Task is reachable (as Notifications does). */
let LaterTask = null;

function init(pluginApi) {
  api = pluginApi;
  core = pluginApi.core;
  if (core?.Task) LaterTask = class extends core.Task {
    constructor(ticks, action) {
      // Not keyed to the player: a click must not cancel it.
      super(ticks);
      this.action = action;
    }

    execute() {
      this.stop();
      this.action();
    }
  };
  data = JSON.parse(fs.readFileSync(path.join(__dirname, "..", "data", "leagues.json"), "utf8"));
  // A world whose plugin config names a league runs it: every login is the league character.
  const type = worldLeagueType();
  if (type === null) return;
  api.setWorldProfile(profileFor(type));
  const { label, flags } = data.worldType;
  api.setWorldType({ label, flags, activity: league(type).name.split(" - ")[0] });
}

/** The league this world runs (pluginConfig `league:type`), or null for a plain world. */
function worldLeagueType() {
  const type = Number(api.getPluginConfig(LEAGUE_TYPE_CONFIG, 0));
  return league(type) ? type : null;
}

/** The stock catalog and client scripts used by this season. */
function rulesType(type) {
  return variants[type]?.baseType ?? type;
}

function worldLeague() {
  return rulesType(worldLeagueType());
}

function profileFor(type) {
  return variants[type]?.profile ?? LEAGUE_PROFILE;
}

function isLeagueProfile(player) {
  return leagueProfiles.has(player?.getProfile?.());
}

/** The character's saved season, including custom seasons with their own save slots. */
function leagueTypeOf(player) {
  if (!isLeagueProfile(player)) return null;
  const type = Number(player.getAttribute?.(LEAGUE_TYPE_ATTRIBUTE));
  return data.leagues[rulesType(type)] && profileFor(type) === player.getProfile() ? type : null;
}

/** The character's stock rules for the existing gameplay hooks. */
function leagueOf(player) {
  return rulesType(leagueTypeOf(player));
}

function league(type) {
  const variant = variants[type];
  if (variant) {
    const base = data.leagues[variant.baseType];
    const shift = variant.relicTierShift ?? 0;
    const shiftTiers = tiers => Object.fromEntries(Object.entries(tiers ?? {}).map(([tier, value]) => [Number(tier) + shift, value]));
    return { ...base, ...variant, xpMultiplier: { ...base.xpMultiplier, fromTier: shiftTiers(base.xpMultiplier.fromTier) } };
  }
  return data.leagues[type] ?? null;
}

/** A season's tier passives, including any additions to its base league's rules. */
function passives(type) {
  const rules = league(type);
  const shift = rules?.relicTierShift ?? 0;
  const base = Object.fromEntries(Object.entries(rules?.passives ?? {}).map(([key, entry]) => [key, {
    ...entry,
    fromTier: typeof entry.fromTier === "number" ? entry.fromTier + shift
      : Object.fromEntries(Object.entries(entry.fromTier ?? {}).map(([tier, value]) => [Number(tier) + shift, value])),
  }]));
  return rules?.passiveOverrides ? { ...base, ...rules.passiveOverrides } : base;
}

/** The league a new league character joins: the world's, or the data's default if the config named a type the data does not know. */
function configuredType() {
  return worldLeagueType() ?? Number(data.default);
}

/** The highest relic tier (0-based) the player has unlocked, or -1; LeagueRelics answers. */
function highestTier(player) {
  const query = { player, tier: -1 };
  api.emitCustomEvent("league:highest-tier", query);
  return Number.isInteger(query.tier) ? query.tier : -1;
}

/** The profile's XP rate: the league's base, raised by the relic tiers reached (Wiki tier passives). */
function xpMultiplier(player) {
  const type = leagueTypeOf(player);
  if (type === null) return 1;
  const { base, fromTier } = league(type).xpMultiplier;
  const tier = highestTier(player);
  let rate = base;
  for (const [from, value] of Object.entries(fromTier ?? {})) {
    if (tier >= Number(from) - 1) rate = Math.max(rate, value);
  }
  return rate + Prestige.state(player, type).count;
}

/** The client's date varbit: whole days since 27 February 2002 (data.runedayEpoch). */
function runeday(now = Date.now()) {
  return Math.floor((now - Date.parse(data.runedayEpoch)) / 86400000);
}

function message(key, values = {}) {
  return data.messages[key].text.replace(/\{(\w+)\}/g, (match, name) => values[name] ?? match);
}

/** Runs `action` after `ticks` ticks if the player is still online. */
function later(player, ticks, action) {
  const manager = api.getTaskManager?.();
  if (!LaterTask || typeof manager?.submit !== "function") return;
  manager.submit(new LaterTask(ticks, () => {
    if (player.isRegistered?.() !== false) action();
  }));
}

/** Whether the bank would take all `amount` of this item: a free slot or its placeholder, or a stack of it that stays within the item limit. */
function bankHasRoom(player, itemId, amount = 1) {
  return player.getBank(core.Bank.getTabForItem(player, itemId)).getAddableAmount(new core.Item(itemId, amount)) >= amount;
}

/** Puts an item straight in the bank, a note as its item, when it has room for all of it; false banks none and leaves it to the caller. */
function bank(player, itemId, amount) {
  const id = core.ItemDefinition.forId(itemId)?.unNote?.() ?? itemId;
  if (amount <= 0 || !bankHasRoom(player, id, amount)) return false;
  player.getBank(core.Bank.getTabForItem(player, id)).add(new core.Item(id, amount), true);
  return true;
}

/** The item's noted form, or the item itself when it has none (or is a note already). */
function noted(itemId) {
  const definition = core.ItemDefinition.forId(itemId);
  if (definition?.isNoted?.()) return itemId;
  const note = definition?.getNoteId?.() ?? -1;
  return note > 0 ? note : itemId;
}

module.exports = {
  init, later, isLeagueProfile, leagueOf, leagueTypeOf, league, passives, worldLeague, worldLeagueType, rulesType,
  configuredType, highestTier, xpMultiplier, runeday, message,
  bankHasRoom, bank, noted,
  LEAGUE_TYPE_ATTRIBUTE, RESET_PENDING_ATTRIBUTE, LEAGUE_PROFILE, LEAGUE_TYPE_CONFIG,
  get data() { return data; },
  get api() { return api; },
  get core() { return core; },
};
