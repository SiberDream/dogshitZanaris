"use strict";

const Mode = require("../league/Common.LeagueMode");
const Areas = require("./Common.LeagueAreaUnlocks");
const AreaInterface = require("./Interface.LeagueAreaUnlocks");
const Teleport = require("./Teleport.LeagueAreaUnlocks");

const DEMONIC_PACTS = 6;
const WAYSTONE_PREFIX = "league_6_yama_waystone_";
const ROOTS = "league_6_yama_roots_corner";
const SCENERY = 10;
const GROUND_DECORATION = 22;
const { placements } = require("../data/league-waystones.json");
const CORNERS = [[0, 0], [0, 1], [1, 0], [1, 1]];
const waystones = new Map();

function spawn() {
  const type = Areas.configuredAreaType(Mode.worldLeagueType());
  const lair = Areas.league(type)?.lair;
  if (type !== DEMONIC_PACTS && !lair) return;
  const { CacheDefinitions, GameObject, Location, ObjectManager, RegionManager } = Areas.core;
  const roots = CacheDefinitions.getLocId(ROOTS);
  for (const [area, x, y, rotation, rootRotations] of placements) {
    const id = CacheDefinitions.getLocId(WAYSTONE_PREFIX + area);
    if (id == null) continue;
    const region = Areas.areaByName(area === "desert" ? "kharidian desert" : area);
    if (!region) continue;
    if (type !== DEMONIC_PACTS && region.id !== lair.area) continue;
    waystones.set(id, region.id);
    RegionManager.loadMapFiles(x, y);
    ObjectManager.register(new GameObject(id, new Location(x, y, 0), SCENERY, rotation, null), true);
    if (roots == null) continue;
    for (const [corner, [dx, dy]] of CORNERS.entries()) {
      ObjectManager.register(new GameObject(roots, new Location(x + dx, y + dy, 0), GROUND_DECORATION, rootRotations[corner], null), true);
    }
  }
}

function channel({ player, object }) {
  const type = Areas.leagueOf(player);
  const areaId = waystones.get(object?.getId?.());
  if (type === null || areaId === undefined) return false;
  if (type === DEMONIC_PACTS) return AreaInterface.open({ player });
  const lair = Areas.league(type)?.lair;
  if (lair?.area !== areaId || !Areas.unlocked(player).includes(areaId)) return false;
  return Teleport.cast(player, type, { teleport: lair.entry });
}

function channelArea({ player, object }) {
  const type = Areas.leagueOf(player);
  const areaId = waystones.get(object?.getId?.());
  if (areaId === undefined || (type !== DEMONIC_PACTS && Areas.league(type)?.lair?.area !== areaId)) return false;
  return AreaInterface.open({ player, areaId });
}

function channelActions() {
  const { CacheDefinitions } = Areas.core;
  const actions = { Channel: channel };
  for (const [area] of placements) {
    const id = CacheDefinitions.getLocId(WAYSTONE_PREFIX + area);
    const action = id === null ? null : CacheDefinitions.getObject(id)?.actions?.[1];
    if (action) actions[action] = channelArea;
  }
  return actions;
}

module.exports = function attach(api) {
  api.onServerStartup(spawn);
  api.onObjectInteraction("Waystone", channelActions());
};
