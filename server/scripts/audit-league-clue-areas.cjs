#!/usr/bin/env node
"use strict";

/**
 * Lists every clue step (every tier, beginner included) whose tile no league area names, so that
 * `league:area-at` answers "open" and a league player gets it whatever they have unlocked (the
 * Burthorpe Games Room emote step on a Varlamore-only Demonic Pacts character). Such a square is
 * either truly open (Tutorial Island, an instance) or an off-map square the area data has not
 * named yet (league-areas.json `squares`).
 *
 * Usage (after `yarn build`): node scripts/audit-league-clue-areas.cjs [leagueType=6] [--all]
 * --all prints every step with its area. --requirements prints the route evidence for every
 * clue family and tests every unlock combination. Exits 1 when an open step is not listed in
 * ALLOWED_OPEN below.
 */
const path = require("node:path");
process.chdir(path.join(__dirname, ".."));
const { Server } = require("../dist/Server");
Server.installProductionPathResolver();
const { CachePipeline } = require("../dist/game/cache/CachePipeline");
CachePipeline.initialize();
const { PluginManager } = require("../dist/plugins/PluginManager");
const core = PluginManager.getCoreApi();
const Common = require("../plugins/modes/leagueareas/Common.LeagueAreaUnlocks");
const Regions = require("../plugins/modes/leagueareas/Regions.LeagueAreaUnlocks");
const Catalogue = require("../plugins/treasuretrails/trails/Catalogue.TreasureTrails");
const Runtime = require("../plugins/treasuretrails/trails/Runtime.TreasureTrails");
const League = require("../plugins/treasuretrails/trails/LeagueAreas.TreasureTrails");
const Requirements = require("../plugins/treasuretrails/trails/data/league-clue-requirements.json");
const BeginnerData = require("../plugins/treasuretrails/beginner/Data.BeginnerTreasureTrails");
const { TIERS } = require("../plugins/treasuretrails/trails/Tiers.TreasureTrails");

const LEAGUE_AREAS = require("../plugins/modes/data/league-areas.json");
const CLUE_AREAS = require("../plugins/treasuretrails/trails/data/league-clue-areas.json");

/** Squares no area names on purpose, in every league (map square "x,y" -> why). */
const ALLOWED_OPEN = {
  "47,74": "the Abyssal Nexus, fairy ring DIP (Wiki leagueRegion General)",
};
/** Sailing-only squares: the clue rule refuses them to every league character. */
const SAILING = new Map(CLUE_AREAS.sailing.squares.map(([x, y, name]) => [`${x},${y}`, name]));

const args = process.argv.slice(2);
const type = Number(args.find(a => /^\d+$/.test(a)) ?? 6);
const all = args.includes("--all");
const requirements = args.includes("--requirements");
Common.init({ core, emitCustomEvent() {}, getPluginConfig: (_, d) => d });
// A league's override that opens a square (area null: Zanaris, Puro-Puro, the Abyss in Demonic Pacts).
for (const override of LEAGUE_AREAS.leagues[type]?.overrides ?? []) {
  if (override.area !== null) continue;
  const [minX, minY, maxX, maxY] = override.rect;
  for (let x = minX; x <= maxX; x++) for (let y = minY; y <= maxY; y++) ALLOWED_OPEN[`${x},${y}`] ??= `league override: ${override._comment ?? "open"}`;
}

const rows = [];
const catalogues = new Map();
const beginner = BeginnerData.load(core);
function add(tier, step, what, location) {
  // A step with no tile (an elite "kill a ..." cryptic) reads as 0,0: it is open everywhere.
  if (!location || (location.x === 0 && location.y === 0)) return;
  const area = Regions.areaAt(type, location.x, location.y);
  rows.push({ tier, key: step.key, text: String(step.text ?? step.description ?? "").replace(/<br>/g, " ").slice(0, 90), family: step.family ?? "", what, ...location, square: `${location.x >> 6},${location.y >> 6}`,
    area: area == null ? null : Common.area(area).key });
}
for (const tier of TIERS) {
  if (tier.name === "beginner") continue;
  const catalogue = Catalogue.load(core, tier);
  catalogues.set(tier.name, catalogue);
  for (const step of catalogue.steps) {
    add(tier.name, step, "target", step.location);
    if (step.stash) add(tier.name, step, "stash", step.stash.location);
  }
}
for (const step of [...beginner.steps, ...beginner.hotcold]) {
  add("beginner", step, "target", step.location);
  if (step.stash) add("beginner", step, "stash", step.stash.location);
}

const never = rows.filter(r => SAILING.has(r.square));
const open = rows.filter(r => r.area == null && !SAILING.has(r.square));
if (all) for (const r of rows) console.log(`${r.tier}\t${r.family}\t${r.key}\t${r.what}\t${r.x},${r.y},${r.z}\t${r.square}\t${r.area ?? "OPEN"}`);
console.log(`league ${type}: ${rows.length} step tiles, ${never.length} never given (Sailing only), ${open.length} in squares no area names`);
const bySquare = new Map();
for (const r of open) bySquare.set(r.square, [...(bySquare.get(r.square) ?? []), r]);
let unexplained = 0;
for (const [square, list] of [...bySquare].sort()) {
  const why = ALLOWED_OPEN[square];
  if (!why) unexplained++;
  console.log(`\n${square}${why ? ` (open: ${why})` : ""}`);
  for (const r of list) console.log(`  ${r.tier}\t${r.family}\t${r.key}\t${r.what}\t${r.x},${r.y},${r.z}\t${r.text}`);
}
// Kill steps have no tile: the clue rule reads where their NPCs spawn (npc-spawns.json).
const NPC_SPAWNS = require("../data/definitions/npc-spawns.json");
console.log("\nkill steps (areas of their NPCs' world spawns; none = spawned only by content, open everywhere)");
for (const tier of TIERS) {
  if (tier.name === "beginner") continue;
  for (const step of catalogues.get(tier.name).steps) {
    if (step.target !== "kill") continue;
    const ids = new Set(step.npcIds);
    const areas = new Set(NPC_SPAWNS.filter(e => ids.has(e.id ?? core.NpcIdentifiers[e.key]))
      .map(e => Regions.areaAt(type, e.x, e.y)).map(id => (id == null ? "OPEN" : Common.area(id).key)));
    console.log(`  ${tier.name}\t${step.key}\t${[...areas].join(", ") || "none"}`);
  }
}
if (requirements) {
  let unlocked = [];
  const player = {};
  const api = {
    core, getPluginConfig: (_, fallback) => fallback,
    onCustomEvent() {}, onItemAction() {}, onNpcOption() {}, onObjectInteraction() {},
    persistAttribute() {}, onDig() {},
    emitCustomEvent(name, query) {
      if (name === "league:profile") query.league = type;
      if (name === "league:areas") {
        query.unlocked = unlocked;
        query.unlockedKeys = unlocked.map(id => Common.area(id).key);
      }
      if (name === "league:area-at") {
        query.area = Regions.areaAt(query.base ? null : type, query.x, query.y);
        query.key = query.area == null ? null : Common.area(query.area).key;
      }
    },
  };
  Runtime(new Proxy(api, { get: (target, key) => target[key] ?? (() => {}) }));
  const byObj = core.CacheDefinitions.getObjNames();
  const allItems = new Set(byObj.values());
  const allAreas = new Set([...Common.areas.values()].map(area => area.key));
  const datasets = [
    ["beginner", [...beginner.steps, ...beginner.hotcold, ...beginner.tasks]],
    ...[...catalogues].map(([name, c]) => [name, [...new Map([...c.steps, ...c.songs, ...c.tasks.values()].map(step => [step.key, step])).values()]]),
  ];
  const keys = new Set(datasets.flatMap(([, steps]) => steps.map(step => step.key)));
  for (const [kind, entries] of Object.entries(Requirements)) {
    if (kind.startsWith("_")) continue;
    for (const [key, routes] of Object.entries(entries)) {
      if (!(kind === "items" ? allItems : keys).has(key) || routes.flat(2).some(area => !allAreas.has(area))) {
        console.error(`Unknown ${kind} clue requirement key or region: ${key}`);
        unexplained++;
      }
    }
  }
  const profile = LEAGUE_AREAS.leagues[type];
  const combinations = profile ? unlockCombinations(profile) : type === 1 ? [[[...Common.areas].find(([, area]) => area.key === "kourend")[0]]] : [];
  console.log("\ntier\tkey\ttarget\tadditional regions\titems\ttext");
  for (const [tier, steps] of datasets) for (const step of steps) {
    const outfits = step.outfits ?? (step.equipment ? [step.equipment] : []);
    const items = [...outfits.flat(), step.answer, step.itemId != null && step.kind === "charlie-task" ? step.itemId : null].filter(Boolean)
      .map(value => Number.isInteger(value) ? byObj.get(value) : value.anyOf?.map(id => byObj.get(id)).join("|") ?? `group:${value.group}`);
    const rules = Requirements.steps[step.key] ?? Requirements.music[step.key] ?? Requirements.falo[step.key]
      ?? Requirements.sherlock[step.key];
    const target = rows.find(row => row.key === step.key && row.what === "target")?.area ?? step.target ?? step.kind ?? "";
    console.log([tier, step.key, target, rules ? JSON.stringify(rules) : "", items.join(", "), String(step.text ?? "").replace(/<br>/g, " ")].join("\t"));
  }
  const empty = new Map(["beginner", ...TIERS.map(tier => tier.name)].map(name => [name, 0]));
  for (const combination of combinations) {
    unlocked = combination;
    const hotcold = League.openSteps(player, beginner.hotcold).length > 0;
    const charlie = beginner.tasks.some(task => League.assignmentOpen(player, "charlie", task));
    if (!League.openSteps(player, beginner.steps).some(step => (step.kind !== "hotcold" || hotcold) && (step.kind !== "charlie" || charlie)))
      empty.set("beginner", empty.get("beginner") + 1);
    for (const tier of TIERS.filter(tier => tier.name !== "beginner")) {
      if (!Runtime.eligibleSteps(player, Runtime.data(tier)).length) empty.set(tier.name, empty.get(tier.name) + 1);
    }
  }
  console.log(`\n${combinations.length} unlock combinations, empty pools without clue relics: ${JSON.stringify(Object.fromEntries(empty))}`);
}

function unlockCombinations(profile) {
  const result = [];
  const mandatory = [...profile.defaults];
  const first = profile.firstPick;
  function choose(keys, start, count) {
    result.push(keys);
    if (count === 0) return;
    for (let index = start; index < choices.length; index++) choose([...keys, choices[index]], index + 1, count - 1);
  }
  const choices = profile.areas.filter(id => !mandatory.includes(id) && id !== first);
  if (first && !mandatory.includes(first)) {
    result.push(mandatory);
    choose([...mandatory, first], 0, profile.thresholds.length - 1);
  } else {
    choose(mandatory, 0, profile.thresholds.length);
  }
  return result;
}

process.exit(unexplained ? 1 : 0);
