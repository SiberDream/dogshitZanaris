/**
 * Shared by the LeagueRelics units: the data (league-relics.json, plus leagues.json for each
 * league's name, colour and unlock graphic), a character's league (LeagueMode's `league:profile`),
 * its chosen relics and points, and the catalog lookups.
 */
const fs = require("fs");
const path = require("path");
const variants = require("../data/league-variants.json");
const Prestige = require("../league/PrestigeState.LeagueMode");

/** Chosen relics: tier index (0-7) -> slot (1-3). */
const RELICS_ATTRIBUTE = "league:relics";
const PRESTIGE_EXTRA_ATTRIBUTE = "league-x:prestige-extra-relic";

let api = null;
let core = null;
let data = null;
let leagues = null;

function init(pluginApi) {
  api = pluginApi;
  core = pluginApi.core;
  const dir = path.join(__dirname, "..", "data");
  data = JSON.parse(fs.readFileSync(path.join(dir, "league-relics.json"), "utf8"));
  leagues = JSON.parse(fs.readFileSync(path.join(dir, "leagues.json"), "utf8")).leagues;
  cacheCatalogs.clear();
  variantCatalogs.clear();
}

function profileOf(player) {
  const query = { player, league: null, leagueType: null };
  api.emitCustomEvent("league:profile", query);
  const type = query.league;
  query.league = type !== null && data.leagues[type] && leagues[type] ? Number(type) : null;
  return query;
}

/** The league whose rules a character uses, or null for a main character. */
function leagueOf(player) {
  return profileOf(player).league;
}

/** The league whose numbers Grid Master's perks take: Raging Echoes, which most of them come from. */
const GRID_EFFECT_LEAGUE = 5;

/** A Grid Master character's claimed perks as relic keys (`gridmaster:relics`), or null for anyone else. */
function gridPerks(player) {
  const query = { player, keys: null };
  api.emitCustomEvent("gridmaster:relics", query);
  return Array.isArray(query.keys) ? query.keys : null;
}

/** Whether a league's character loses this item on death: Trailblazer (2020)'s axe, pickaxe and harpoon (`infernalGathering.destroyOnDeath`). */
function destroyedOnDeath(type, itemId) {
  const gathering = data.effects.infernalGathering;
  return gathering.destroyOnDeath.includes(type) && [gathering.axe, gathering.pickaxe, gathering.harpoon].includes(itemId);
}

/** Per-relic source-season settings in a variant, otherwise the character's rules or Grid Master's. */
function effectLeague(player, effect) {
  const settings = effect && variants[seasonOf(player)]?.effectSettings?.[effect.key];
  return settings ?? leagueOf(player) ?? (gridPerks(player) ? GRID_EFFECT_LEAGUE : null);
}

/** Catalogs built from the cache (data `fromCache`), by league type. */
const cacheCatalogs = new Map();
const variantCatalogs = new Map();

function slug(name) {
  return String(name).toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/(^-|-$)/g, "");
}

function enumEntries(id) {
  return [...core.CacheDefinitions.getEnumValues(id).entries()].sort(([a], [b]) => a - b);
}

/**
 * The current league's catalog as the cache holds it: the league struct's tier enum, each tier's
 * cost, passive struct and relic enum, each relic's name and description (the params the relic
 * interface reads). A relic struct naming an item (Demonic Pacts' `relicItemParam`, 2049) hands
 * it out, and like every item relic is unlocked in a bank (the captured rule, 237/01102).
 */
function catalogFromCache(type) {
  const { params } = data;
  const { CacheDefinitions } = core;
  const leagueParams = CacheDefinitions.getStructParams(league(type).struct);
  const itemParam = cacheLeague(type)?.relicItemParam;
  const tiers = enumEntries(leagueParams.get(params.tiersEnum)).map(([, tierStruct]) => {
    const tierParams = CacheDefinitions.getStructParams(tierStruct);
    const passiveStruct = tierParams.get(params.tierPassive);
    const relics = enumEntries(tierParams.get(params.tierRelics)).map(([, relicStruct]) => {
      const relicParams = CacheDefinitions.getStructParams(relicStruct);
      const name = String(relicParams.get(params.relicName) ?? "");
      const item = itemParam === undefined ? undefined : relicParams.get(itemParam);
      const grants = Number.isInteger(item) && item > 0 ? [item] : [];
      return {
        key: slug(name), name, description: String(relicParams.get(params.relicDescription) ?? ""),
        grants, requiresBank: grants.length > 0, struct: relicStruct,
        iconParams: Object.fromEntries(Object.keys(params.icons).map(param => [param, relicParams.get(Number(param))]).filter(([, value]) => Number.isInteger(value))),
      };
    });
    return {
      cost: Number(tierParams.get(params.tierCost)) || 0,
      passive: String(CacheDefinitions.getStructParams(passiveStruct)?.get(params.passiveText) ?? ""),
      relics, struct: tierStruct, passiveStruct,
    };
  });
  return { fromCache: true, tiers };
}

/** The effects entry describing a cache-read league (Demonic Pacts' `demonicPacts`), or null. */
function cacheLeague(type) {
  return Object.values(data.effects).find((entry) => entry?.cacheLeague === true && [].concat(entry.league).includes(Number(type))) ?? null;
}

/** A league's tiers and relics: the data's, or the cache's own for a league marked `fromCache`. */
function catalog(type, season = type) {
  const row = data.leagues[type];
  if (!row) return null;
  const variant = variants[season];
  if (variant?.baseType === Number(type) && variant.relicReplacements) {
    if (!variantCatalogs.has(season)) {
      const tiers = row.tiers.map((tier) => ({
        ...tier,
        relics: tier.relics.filter(relic => !variant.removedRelics?.includes(relic.key)).map((relic) => {
          const replacement = variant.relicReplacements[relic.key];
          if (!replacement) return { ...relic, ...variant.relicOverrides?.[relic.key] };
          const source = catalog(replacement.sourceType);
          const imported = source.tiers.flatMap((entry) => entry.relics).find(({ key }) => key === replacement.key);
          if (!imported) throw new Error(`Unknown relic ${replacement.key} in league ${replacement.sourceType}`);
          return { ...imported, ...variant.relicOverrides?.[imported.key], iconSprite: source.iconSprite, replaces: relic.key, migrate: replacement.migrate === true };
        }),
      }));
      if (variant.relicStarterTier) {
        const source = catalog(variant.relicStarterTier.sourceType);
        const starter = source.tiers[variant.relicStarterTier.tier];
        tiers.unshift({ ...starter, passive: "", relics: starter.relics.map(relic => ({ ...relic, iconSprite: source.iconSprite })) });
      }
      tiers.forEach((tier, index) => {
        if (variant.relicTierCosts) tier.cost = variant.relicTierCosts[index];
        tier.passive = variant.relicTierPassives?.[index] ?? tier.passive;
      });
      variantCatalogs.set(season, { ...row, tiers });
    }
    return variantCatalogs.get(season);
  }
  if (!row.fromCache) return row;
  if (!cacheCatalogs.has(type)) cacheCatalogs.set(type, catalogFromCache(type));
  return cacheCatalogs.get(type);
}

/** The struct ids the relic interface's scripts take for a relic and its tier's passive. */
function structIds(type, tier, slot, season = type) {
  const tierRow = catalog(type, season)?.tiers[tier];
  if (tierRow?.struct !== undefined) {
    return { relicStruct: tierRow.relics[slot - 1]?.struct, passiveStruct: tierRow.passiveStruct };
  }
  const id = ids(type);
  return { relicStruct: tierRow?.relics[slot - 1]?.struct ?? id.relicStruct(tier, slot), passiveStruct: id.passiveStruct(tier) };
}

function league(type) {
  return leagues[type] ?? null;
}

function relic(type, tier, slot, season = type) {
  return catalog(type, season)?.tiers[tier]?.relics[slot - 1] ?? null;
}

function savedPicks(player) {
  const value = player.getAttribute(RELICS_ATTRIBUTE);
  return value && typeof value === "object" && !Array.isArray(value) ? value : {};
}

/** A replacement is saved by key so an old numeric pick cannot silently turn into the new relic. */
function chosen(player, season = seasonOf(player)) {
  const picks = savedPicks(player);
  const variant = variants[season];
  if (!variant?.relicReplacements) return picks;
  const { tiers } = catalog(variant.baseType, season);
  const resolved = {};
  for (const [tier, pick] of Object.entries(picks)) {
    const relics = tiers[tier]?.relics ?? [];
    if (typeof pick === "string") {
      const index = relics.findIndex(({ key, replaces }) => replaces && key === pick);
      if (index !== -1) resolved[tier] = index + 1;
    } else if (!relics[pick - 1]?.replaces) {
      resolved[tier] = pick;
    }
  }
  return resolved;
}

/** The season's own type. Relic effects still use the character's base league. */
function seasonOf(player) {
  return profileOf(player).leagueType;
}

function retiredRelics(season) {
  return variants[season]?.retiredRelics ?? [];
}

function canPick(player, relic) {
  return !!relic && !retiredRelics(seasonOf(player)).includes(relic.key);
}

function tierShift(season) {
  return variants[season]?.relicTierShift ?? 0;
}

function points(player) {
  const query = { player, points: 0, tasks: 0 };
  api.emitCustomEvent("league:points", query);
  return query.points | 0;
}

/** The highest tier index chosen, or -1. */
function highestTier(player) {
  const season = seasonOf(player);
  let highest = Object.keys(chosen(player, season)).reduce((value, tier) => Math.max(value, Number(tier)), -1);
  if (permanentKeys(player, season).length) catalog(leagueOf(player), season).tiers.forEach((_row, tier) => {
    if (earnedPrestigeTier(player, tier, season)) highest = Math.max(highest, tier);
  });
  return highest;
}

function permanentKeys(player, season = seasonOf(player)) {
  return Prestige.state(player, season).relics;
}

function prestigeTierOwned(player, tier, season = seasonOf(player)) {
  const keys = permanentKeys(player, season);
  if (keys.length === 0) return false;
  const choices = catalog(leagueOf(player), season).tiers[tier]?.relics.filter(relic => canPick(player, relic));
  return choices?.length > 0 && choices.every(relic => keys.includes(relic.key));
}

function earnedPrestigeTier(player, tier, season = seasonOf(player)) {
  return prestigeTierOwned(player, tier, season) && points(player) >= catalog(leagueOf(player), season).tiers[tier].cost;
}

/** A fully permanent earlier tier leaves a regular pick available for the final tier. */
function hasCarryTier(player, type, season) {
  return catalog(type, season).tiers.slice(0, -1).some((_tier, index) => prestigeTierOwned(player, index, season));
}

function prestigeExtra(player, type = leagueOf(player), season = seasonOf(player)) {
  if (permanentKeys(player, season).length === 0) return null;
  const tiers = catalog(type, season).tiers;
  const tier = tiers.length - 1;
  if (chosen(player, season)[tier] === undefined) return null;
  const key = player.getAttribute(PRESTIGE_EXTRA_ATTRIBUTE);
  const index = key ? tiers[tier].relics.findIndex(relic => relic.key === key) : -1;
  if (index === -1 || !hasCarryTier(player, type, season)) return null;
  return { tier, slot: index + 1, relic: tiers[tier].relics[index] };
}

function canSpendCarry(player, tier) {
  const { league, leagueType } = profileOf(player);
  if (permanentKeys(player, leagueType).length === 0) return false;
  const { tiers } = catalog(league, leagueType);
  return tier === tiers.length - 1 && chosen(player, leagueType)[tier] !== undefined &&
    !prestigeExtra(player, league, leagueType) && hasCarryTier(player, league, leagueType) &&
    points(player) >= tiers[tier].cost;
}

/** Whether the character chose relic `key` in its own league's catalog. */
function hasRelic(player, key, { league: type, leagueType: season } = profileOf(player)) {
  if (type === null) return gridPerks(player)?.includes(key) === true;
  const picks = chosen(player, season);
  if (permanentKeys(player, season).includes(key) || prestigeExtra(player, type, season)?.relic.key === key) return true;
  if (catalog(type, season).tiers.some((tier, tierIndex) => tier.relics[picks[tierIndex] - 1]?.key === key)) return true;
  return reloadedPick(player, type, picks)?.key === key;
}

/** The extra pick Reloaded gives (Raging Echoes' tier 4): { tier, slot } saved beside the tiers' picks. */
const RELOADED_ATTRIBUTE = "league:relics-extra";

/** The tiers Reloaded's extra pick may come from in a league: the league's own (`leagueTiers`), else `tiers`. */
function reloadedTiers(effect, type) {
  return effect.leagueTiers?.[type] ?? effect.tiers;
}

/** The relic of the extra pick, while the character holds Reloaded itself; else null. */
function reloadedPick(player, type = leagueOf(player), picks = chosen(player)) {
  const effect = data.effects.reloaded;
  if (!effect || ![].concat(effect.league).includes(type)) return null;
  const holds = catalog(type).tiers.some((tier, tierIndex) => tier.relics[picks[tierIndex] - 1]?.key === effect.key);
  const extra = player.getAttribute(RELOADED_ATTRIBUTE);
  if (!holds || !extra || !reloadedTiers(effect, type).includes(extra.tier)) return null;
  return relic(type, extra.tier, extra.slot);
}

/**
 * An effect applies to a player character in one of the effect's leagues (`league`: a type, or
 * several for a relic both leagues have) who chose its relic (`key`, or one of its `aliases`).
 */
function effectActive(player, effect) {
  if (player?.isPlayer?.() !== true) return false;
  const profile = profileOf(player);
  const { league, leagueType } = profile;
  const keys = [effect.key, ...(effect.aliases ?? [])];
  // A Grid Master perk is its relic's effect, whichever league the effect is listed under.
  if (league === null) {
    const perks = gridPerks(player);
    return perks !== null && keys.some((key) => perks.includes(key));
  }
  const effectLeagues = [].concat(effect.league);
  if (!effectLeagues.includes(league) && !effectLeagues.includes(leagueType)) return false;
  return keys.some((key) => hasRelic(player, key, profile));
}

/** Virtual struct and enum ids for a league's catalog: the client reads them as if from the cache. */
function ids(type) {
  const base = data.virtualIdBase + Number(type) * 1000;
  return {
    tiersEnum: base,
    tierStruct: (tier) => base + 10 + tier,
    passiveStruct: (tier) => base + 20 + tier,
    relicsEnum: (tier) => base + 30 + tier,
    relicStruct: (tier, slot) => base + 100 + tier * 3 + (slot - 1),
  };
}

/** True while a relic builds a hit derived from another (a splash), so relics that scale hits leave it alone. */
let buildingDerivedHit = false;

/** Runs `build` (which constructs a PendingHit) as a derived hit; see `isBuildingDerivedHit`. */
function derivedHit(build) {
  buildingDerivedHit = true;
  try {
    return build();
  } finally {
    buildingDerivedHit = false;
  }
}

function isBuildingDerivedHit() {
  return buildingDerivedHit;
}

/** The attacker's max hit as combat computes it for a hit (the formulas, the ranged modifiers, a spell's bounds). */
function maxHitFor(attacker, target, combatType) {
  const { CombatType, DamageFormulas, PluginManager } = core;
  if (combatType === CombatType.MAGIC) return DamageFormulas.sourceHitBounds(attacker, combatType, target).maximum;
  const max = DamageFormulas.sourceMaxHit(attacker, combatType);
  return combatType === CombatType.RANGED ? PluginManager.modifyRangedMaxHit(attacker, target, max) : max;
}

/** Whether the bank would take all `amount` of this item: a free slot or its placeholder, or a stack of it that stays within the item limit. */
function bankHasRoom(player, itemId, amount = 1) {
  return player.getBank(core.Bank.getTabForItem(player, itemId)).getAddableAmount(new core.Item(itemId, amount)) >= amount;
}

/** Puts a gathered item straight in the bank when it has room for all of it; false banks none and leaves it with the player. */
function bank(player, itemId, amount) {
  if (amount <= 0 || !bankHasRoom(player, itemId, amount)) return false;
  player.getBank(core.Bank.getTabForItem(player, itemId)).add(new core.Item(itemId, amount), true);
  return true;
}

/**
 * Whether `amount` of a relic's processed gather (Hotfoot's or Infernal Gathering's cooked fish or
 * bar) has somewhere to go: the inventory takes it all, or an open container or banking relic answers
 * `storage:room` for it. Otherwise the gather stays raw, and its gatherer and containers handle it as
 * they would without the relic (an open fish barrel takes raw fish only: cooking a catch it had room
 * for lost it to a full inventory; ours).
 */
function processedHasRoom(player, skill, itemId, amount) {
  if (player.getInventory().getAddableAmount(new core.Item(itemId, amount)) >= amount) return true;
  const request = { player, itemId, skill, room: false };
  api.emitCustomEvent("storage:room", request);
  return request.room === true;
}

/**
 * Hands a processed gather nobody stored to the inventory; what it can't hold goes on the floor under
 * the player rather than being lost (ours). Returns the amount dropped.
 */
function deliverProcessed(player, itemId, amount) {
  const inventory = player.getInventory();
  const accepted = Math.min(amount, inventory.getAddableAmount(new core.Item(itemId, amount)));
  if (accepted > 0) inventory.adds(itemId, accepted);
  const dropped = amount - accepted;
  if (dropped > 0) core.ItemOnGroundManager.registers(player, new core.Item(itemId, dropped));
  return dropped;
}

/** The item's noted form, or the item itself when it has none. */
function noted(itemId) {
  const definition = core.ItemDefinition.forId(itemId);
  // A note's own link leads back to the item: a note is already noted.
  if (definition?.isNoted?.()) return itemId;
  const note = definition?.getNoteId?.() ?? -1;
  return note > 0 ? note : itemId;
}

/** Whether more than one of the item can sit in one slot: it stacks, or it has a note. */
function multipliable(itemId) {
  return noted(itemId) !== itemId || core.ItemDefinition.forId(itemId)?.isStackable?.() === true;
}

/**
 * Pickpocket loot multiplied `times` and noted (league relics): coins come as coin pouches, so each
 * copy is another pouch unless `coinsAsPouches` is false; a clue, and an item that neither stacks nor notes, stay as they are (Wiki:
 * Dodgy Deals, "unstackable/unnotable items are not multiplied").
 */
function multipliedLoot(loot, times, { coinsAsPouches = true } = {}) {
  const out = [];
  for (const entry of loot) {
    if (entry.clue || !multipliable(entry.id)) {
      out.push(entry);
    } else if (entry.id === core.ItemIdentifiers.COINS) {
      if (coinsAsPouches) {
        for (let copy = 0; copy < times; copy++) out.push({ ...entry });
      } else {
        out.push({ ...entry, amount: entry.amount * times, pouchMultiplier: times });
      }
    } else {
      out.push({ ...entry, id: noted(entry.id), amount: entry.amount * times });
    }
  }
  return out;
}

/** A potion or an unfinished one, by its name ("Attack potion(3)", "Guam potion (unf)"). */
function isPotion(itemId) {
  const name = core.ItemDefinition.forId(itemId)?.getName?.() ?? "";
  return /\(\d\)$/.test(name) || /\(unf\)$/i.test(name) || /^vial of water$/i.test(name);
}

/** Whether a potion recipe's secondary (its ingredient that is not a potion or a vial) stacks: the production relics leave those alone (Wiki). */
function hasStackableSecondary(recipe) {
  return (recipe?.ingredients ?? []).some(({ id }) => !isPotion(id) && core.ItemDefinition.forId(id)?.isStackable?.() === true);
}

/**
 * A production relic's answer to `skills:actions-per-cycle`: the loop's kind in the relic's
 * `batch` list for that skill makes up to `maxActions` at once (a capped kind, `capped`), else
 * nothing changes. A potion with a stackable secondary is made one at a time. A league's own
 * settings (`leagueBatch`) can replace the list or add kinds to an existing skill. Season settings
 * take precedence over rules-type settings. `mixStackable` lifts the potion rule.
 */
function batchActions(effect, request) {
  const overrides = effect.leagueBatch;
  const own = request.player && overrides
    ? overrides[seasonOf(request.player)] ?? overrides[effectLeague(request.player)]
    : null;
  if (own) effect = { ...effect, ...own };
  const skill = Object.keys(effect.batch).find((name) => core.Skill[name] === request.skill);
  if (!skill || (!effect.batch[skill].includes(request.kind) && !effect.additionalBatch?.[skill]?.includes(request.kind))) return null;
  if (request.kind === "mix" && !effect.mixStackable && hasStackableSecondary(request.recipe)) return null;
  return effect.capped?.[request.kind] ?? effect.maxActions;
}

/** Restores special attack energy and redraws the bar. */
function restoreSpecial(player, percent) {
  player.incrementSpecialPercentage(percent);
  core.CombatSpecial.updateBar(player);
}

/** A message's text; a cache-read league's own wording (its entry's `messages`) wins for its characters. */
function message(key, values = {}, type = null) {
  const own = type === null ? undefined : cacheLeague(type)?.messages?.[key];
  return (own ?? data.messages[key].text).replace(/\{(\w+)\}/g, (match, name) => values[name] ?? match);
}

/**
 * "gauntlet:starting-kit": the Wiki lets some relic items into the Gauntlet. The first carried item
 * `isTool` picks joins the kit; the originals come back on the way out as ever.
 */
function keepInGauntlet(player, carried, isTool) {
  const item = carried.find(isTool);
  if (!item) return;
  player.getInventory().adds(item.id, 1);
  player.getInventory().refreshItems();
}

module.exports = {
  keepInGauntlet, init, leagueOf, effectLeague, destroyedOnDeath, gridPerks, GRID_EFFECT_LEAGUE, catalog, league, relic, chosen, points, highestTier, hasRelic, effectActive, reloadedPick,
  RELOADED_ATTRIBUTE, reloadedTiers, cacheLeague, slug, ids, message, maxHitFor, restoreSpecial, bankHasRoom, bank, noted, multipliable,
  processedHasRoom, deliverProcessed,
  multipliedLoot, isPotion, hasStackableSecondary, batchActions, derivedHit, isBuildingDerivedHit,
  RELICS_ATTRIBUTE, savedPicks, structIds, canPick, seasonOf, retiredRelics,
  PRESTIGE_EXTRA_ATTRIBUTE, permanentKeys, prestigeTierOwned, earnedPrestigeTier, prestigeExtra, canSpendCarry, tierShift,
  get data() { return data; },
  get api() { return api; },
  get core() { return core; },
};
