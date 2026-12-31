"use strict";

const core = require("./Core.Construction");
const { Location, ItemIdentifiers } = core;

// Location keys are the native POH_HOUSE_LOCATION / house advertisement enum (252).
const HOUSE_LOCATIONS = require("./data/house-locations.json");

// Native template ordering: four themes per map column, one theme per source plane.
// Door leaves are ordered unmirrored/mirrored, closed then open.
const HOUSE_STYLES = require("./data/house-styles.json")
  .map(style => style.blueprint ? { ...style, blueprint: ItemIdentifiers[style.blueprint] } : style);

const { DEFAULT_HOUSE_LOCATION } = require("./StorageState.Construction");

function starterHouse(player) {
  const query = { player, location: null };
  core.api.emitCustomEvent("construction:starter-house", query);
  const selected = HOUSE_LOCATIONS.find(location => location.name === query.location);
  return { location: selected ?? DEFAULT_HOUSE_LOCATION, modeSelected: !!selected };
}

function houseLocation(save) {
  return HOUSE_LOCATIONS.find(location => location.id === save.location) ?? DEFAULT_HOUSE_LOCATION;
}

function houseExit(save) {
  const { x, y } = houseLocation(save);
  return new Location(x, y, 0);
}

function houseStyleIndex(save) {
  return Number.isInteger(save.style) && HOUSE_STYLES[save.style] ? save.style : 0;
}

Object.assign(module.exports, { HOUSE_LOCATIONS, HOUSE_STYLES, DEFAULT_HOUSE_LOCATION, starterHouse, houseLocation, houseExit, houseStyleIndex });
