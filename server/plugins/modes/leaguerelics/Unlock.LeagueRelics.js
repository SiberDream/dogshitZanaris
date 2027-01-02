/**
 * Choosing a relic: the checks (a league character, a real slot, the tier's points, no pick in
 * that tier yet, a bank when the relic hands out an item), the save, the captured presentation
 * and the items. Also the "New Relic Available!" popup when points cross a tier's cost, and the
 * selection varbits at login. Relics are permanent (Wiki: a tier's choice cannot be changed).
 */
const Common = require("./Common.LeagueRelics");
const Prestige = require("../league/PrestigeState.LeagueMode");

// Read by the League X gateway's native Display Relics buff rows.
const LEAGUE_X_RELICS_VARP = 6399;
const LEAGUE_X_TIERS_VARP = 6402;

function uid(group, child) {
  return (group << 16) | child;
}

/**
 * The tiers' picks, and Reloaded's: its extra pick in its tier's selection_other varbit, else (while
 * it is unused) the repick varbits of the tiers it may come from, which client script 3697 reads to
 * mark them (rec 1135).
 */
function sendSelections(player) {
  const sender = player.getPacketSender();
  const picks = Common.chosen(player);
  const type = Common.leagueOf(player);
  const permanent = Common.permanentKeys(player);
  const catalog = permanent.length ? Common.catalog(type, Common.seasonOf(player)) : null;
  const extra = Common.prestigeExtra(player, type) ??
    (Common.reloadedPick(player, type, picks) ? player.getAttribute(Common.RELOADED_ATTRIBUTE) : null);
  Common.data.selectionVarbits.forEach((varbit, tier) => {
    const slots = catalog?.tiers[tier]?.relics.flatMap((relic, index) =>
      permanent.includes(relic.key) ? [index + 1] : []) ?? [];
    const [first, second] = slots;
    // The native grid checks two slots. Keep the regular pick in the primary slot
    // when one permanent relic fits in the secondary, and prioritise permanent
    // relics when the tier has two. The server still tracks every unlocked relic.
    sender.sendVarbit(varbit, second ? first : (picks[tier] ?? 0));
    sender.sendVarbit(Common.data.selectionOtherVarbits[tier], second ?? first ?? (extra?.tier === tier ? extra.slot : 0));
  });
  sendRepick(player, type, !extra && holdsReloaded(type, picks));
  const lastTier = (catalog?.tiers.length ?? 0) - 1;
  if (lastTier >= 0 && Common.canSpendCarry(player, lastTier)) {
    sender.sendVarbit(Common.data.repickVarbits[lastTier], 1);
  }
  const season = Common.seasonOf(player);
  if (season === Prestige.TYPE) {
    let active = 0;
    Common.catalog(type, season).tiers.forEach(({ relics }, tier) => relics.forEach((relic, slot) => {
      if (permanent.includes(relic.key) || picks[tier] === slot + 1 || (extra?.tier === tier && extra.slot === slot + 1)) {
        active |= 1 << (tier * 3 + slot);
      }
    }));
    sender.sendConfig(LEAGUE_X_RELICS_VARP, active);
    let selected = 0;
    Common.catalog(type, season).tiers.forEach((_tier, index) => {
      if (picks[index] !== undefined || Common.earnedPrestigeTier(player, index)) selected |= 1 << index;
    });
    sender.sendConfig(LEAGUE_X_TIERS_VARP, selected);
  }
  sender.sendVarbit(Common.data.lastViewedVarbit, 0);
}

/** Whether the picks hold Reloaded itself, in a league that has it. */
function holdsReloaded(type, picks) {
  const effect = Common.data.effects.reloaded;
  if (!effect || ![].concat(effect.league).includes(type)) return false;
  return Common.catalog(type).tiers.some((entry, index) => entry.relics[picks[index] - 1]?.key === effect.key);
}

/** The repick varbits: 1 for each tier Reloaded's extra pick may come from while `open`, else 0. */
function sendRepick(player, type, open) {
  const effect = Common.data.effects.reloaded;
  const tiers = open ? Common.reloadedTiers(effect, type) : [];
  const sender = player.getPacketSender();
  Common.data.repickVarbits.forEach((varbit, tier) => sender.sendVarbit(varbit, tiers.includes(tier) ? 1 : 0));
}

/** The items a relic hands out, by id: a name (names the cache no longer has are skipped; the data says which) or a cache id. */
function grantedItems(relic) {
  const { ItemIdentifiers } = Common.core;
  return (relic.grants ?? []).map((name) => (Number.isInteger(name) ? name : ItemIdentifiers[name])).filter((id) => Number.isInteger(id));
}

/** A replacement pick grants its items, skipping shared grants the character already owns. */
function itemsForPick(player, relic) {
  const items = grantedItems(relic);
  if (items.length === 0) return items;
  const tier = Common.catalog(Common.leagueOf(player), Common.seasonOf(player))?.tiers.find(({ relics }) => relics.includes(relic));
  const shared = tier?.relics.filter(peer => peer !== relic).flatMap(grantedItems) ?? [];
  return items.filter((id) => !shared.includes(id) || !Common.core.Bank.owns(player, id));
}

/**
 * An open bank always qualifies. Some leagues also accept standing by a bank, and
 * cache-read leagues can accept proximity to their Leagues Tutor.
 */
function mayReceiveItems(player, type, bankOpen) {
  if (bankOpen) return true;
  const tutor = Common.cacheLeague(type)?.tutor;
  const bankReach = tutor?.bankReach ?? Common.catalog(type)?.itemRelicBankReach;
  if (bankReach !== undefined) {
    const bank = { player, distance: bankReach, near: false };
    Common.api.emitCustomEvent("league:near-bank", bank);
    if (bank.near) return true;
  }
  if (!tutor) return false;
  const here = player.getLocation();
  return (player.getLocalNpcs?.() ?? []).some((npc) => npc.getDefinition?.()?.getName?.() === tutor.name
    && npc.getLocation().getZ() === here.getZ() && npc.getLocation().isWithinDistance(here, tutor.reach));
}

/** The bank tabs that hold items (the search tab holds none). */
function bankTabs() {
  const { Bank } = Common.core;
  const tabs = [];
  for (let tab = 0; tab < Bank.TOTAL_BANK_TABS; tab++) if (tab !== Bank.BANK_SEARCH_TAB_INDEX) tabs.push(tab);
  return tabs;
}

/**
 * Where each item the relic hands out would go, in the order `grant` delivers them, or null when
 * one has nowhere to go (so a permanent pick is never saved without its items). Item-aware: a
 * stackable item joins its stack in the inventory; the bank stacks everything, so an item already
 * banked takes no slot; a new bank stack takes one slot of the player's bank space, which every
 * tab shares (`Bank.freeSlots`), and a slot in its tab; nothing this plan reserves is counted twice.
 */
function deliveryPlan(player, relic) {
  const { Item, Bank } = Common.core;
  const inventory = player.getInventory();
  const tabs = bankTabs();
  const free = {
    inventory: inventory.getFreeSlots(),
    bank: Bank.freeSlots(player),
    tab: new Map(tabs.map((tab) => [tab, player.getBank(tab).getFreeSlots()])),
  };
  const placed = { inventory: new Set(), bank: new Map(tabs.map((tab) => [tab, new Set()])) };
  const steps = [];
  for (const id of itemsForPick(player, relic)) {
    const item = new Item(id, 1);
    const stackable = item.getDefinition().isStackable();
    if (stackable && (placed.inventory.has(id) || (inventory.contains(id) && inventory.getAddableAmount(item) >= 1))) {
      steps.push({ item, tab: -1 });
      continue;
    }
    if (free.inventory > 0) {
      free.inventory--;
      placed.inventory.add(id);
      steps.push({ item, tab: -1 });
      continue;
    }
    const held = tabs.find((tab) => placed.bank.get(tab).has(id) || (player.getBank(tab).contains(id) && player.getBank(tab).getAddableAmount(item) >= 1));
    if (held !== undefined) {
      steps.push({ item, tab: held });
      continue;
    }
    if (free.bank <= 0) return null;
    const tab = [Bank.getTabForItem(player, id), ...tabs].find((candidate) => free.tab.get(candidate) > 0);
    if (tab === undefined) return null;
    free.bank--;
    free.tab.set(tab, free.tab.get(tab) - 1);
    placed.bank.get(tab).add(id);
    steps.push({ item, tab });
  }
  return steps;
}

function canDeliver(player, relic) {
  return deliveryPlan(player, relic) !== null;
}

/** Why a pick is refused (a message key), or null when it may go ahead. `bankOpen` is the bank as it was when the relic interface opened. */
function refusal(player, type, tier, slot, bankOpen) {
  if (type === null) return "notLeague";
  const relic = Common.relic(type, tier, slot, Common.seasonOf(player));
  if (!Common.canPick(player, relic)) return "noSuchRelic";
  const picked = Common.chosen(player)[tier];
  if (Common.permanentKeys(player).includes(relic.key) || picked === slot ||
      (picked !== undefined && !Common.canSpendCarry(player, tier))) return "alreadyChosen";
  if (Common.points(player) < Common.catalog(type, Common.seasonOf(player)).tiers[tier].cost) return "notEnoughPoints";
  if (relic.requiresBank && grantedItems(relic).length > 0 && !mayReceiveItems(player, type, bankOpen)) return "needsBank";
  if (!canDeliver(player, relic)) return "noRoom";
  return null;
}

/** Delivers the plan `canDeliver` approved: each item to the inventory, else to the bank tab that holds or has room for it. */
function grant(player, relic) {
  for (const { item, tab } of deliveryPlan(player, relic) ?? []) {
    if (tab < 0) player.getInventory().add(item, true);
    else player.getBank(tab).add(item, true);
  }
}

/** A Grid Master perk's relic: Raging Echoes' catalog's, or else Trailblazer Reloaded's. */
function perkRelic(key) {
  return [Common.GRID_EFFECT_LEAGUE, 4]
    .flatMap((type) => Common.catalog(type)?.tiers.flatMap((tier) => tier.relics) ?? [])
    .find((relic) => relic.key === key);
}

/** `league:relic-items` { relic: key } -> items: what that perk hands out, for a tutor to give back. */
function perkItems(query) {
  const found = perkRelic(query?.relic);
  if (found) query.items = grantedItems(found);
}

/**
 * `league:grant-relic` { player, relic: key } -> found: a Grid Master perk just claimed hands out
 * its relic's items (the inventory, else the bank), taken from Raging Echoes' catalog or else
 * Trailblazer Reloaded's, and tells the relic's listeners (`league:relic-unlocked`).
 */
function grantPerk(request) {
  const { player } = request ?? {};
  if (!player || Common.gridPerks(player) === null) return;
  const found = perkRelic(request.relic);
  request.found = found !== undefined;
  if (!found) return;
  if (canDeliver(player, found)) grant(player, found);
  else for (const id of grantedItems(found)) player.getInventory().forceAdd(player, new (Common.core.Item)(id, 1));
  Common.api.emitCustomEvent("league:relic-unlocked", { player, league: Common.GRID_EFFECT_LEAGUE, relic: found.key });
}

/**
 * What a cache-read league says after an unlock, as captured (237/01098): "Congratulations, you've
 * unlocked a new Relic: ..." and, for each item it gave, the item box "You receive an Evil eye.".
 */
function announce(player, type, relic) {
  const own = Common.cacheLeague(type)?.messages;
  if (!own?.unlocked) return;
  player.sendMessage(Common.message("unlocked", { relic: relic.name }, type));
  const { ItemStatementDialogue, DialogueChainBuilder, ItemDefinition } = Common.core;
  const items = grantedItems(relic);
  if (items.length === 0 || !ItemStatementDialogue || !DialogueChainBuilder) return;
  const chain = new DialogueChainBuilder();
  items.forEach((id, index) => {
    const name = ItemDefinition.forId(id)?.getName?.() ?? "";
    const item = `${/^[aeiou]/i.test(name) ? "an" : "a"} ${name}`;
    chain.add(new ItemStatementDialogue(index, id, Common.message("received", { item }, type)));
  });
  player.getDialogueManager?.()?.startDialogues?.(chain);
}

/**
 * Reloaded just chosen (rec 1135): after the congratulations, "You can now pick another relic below
 * tier seven!" and the repick varbits of the tiers its extra pick may come from set to 1.
 */
function offerRepick(player, type, tier) {
  player.sendMessage(Common.message("reloadedRepick", { tier: tier + 1 }, type));
  sendRepick(player, type, true);
}

/**
 * The captured unlock: the selection varbit (the tier's, or for Reloaded's extra pick the tier's
 * selection_other, rec 1135) set to the slot, the animation, the league's graphic, the modal
 * closed, four sounds.
 */
function present(player, type, varbit, slot) {
  const { Animation, Graphic } = Common.core;
  const { interface: ui } = Common.data;
  const sender = player.getPacketSender();
  if (varbit !== undefined) sender.sendVarbit(varbit, slot);
  player.performAnimation(new Animation(ui.unlockAnimation));
  player.performGraphic(new Graphic(Common.league(type).unlockSpotanim, 0, ui.unlockGraphicHeight));
  sender.sendInterfaceRemoval();
  for (const [sound, delay] of ui.unlockSounds) sender.sendSound(sound, 1, delay);
}

/**
 * Chooses relic `slot` (1-3) of `tier` (0-7) for the player, or tells them why not.
 * `bankOpen` is the bank as it was when the relic interface opened (the modal replaces it);
 * callers with no interface pass nothing and the bank as it is now counts.
 * Returns true when the relic was unlocked.
 */
/**
 * Reloaded's extra pick (Raging Echoes' tier 4, Wiki): with Reloaded chosen, one more relic of
 * tiers 1-3, a different one from the tier's own pick, through the same click. Null when this
 * click is not one, else the refusal's message key or "" when it may go ahead.
 */
function reloadedRefusal(player, type, tier, slot, bankOpen) {
  const effect = Common.data.effects.reloaded;
  const picks = Common.chosen(player);
  if (picks[tier] === undefined || !holdsReloaded(type, picks)) return null;
  if (!Common.reloadedTiers(effect, type).includes(tier) || player.getAttribute(Common.RELOADED_ATTRIBUTE)) return null;
  const relic = Common.relic(type, tier, slot);
  if (!Common.canPick(player, relic)) return "noSuchRelic";
  if (picks[tier] === slot) return "alreadyChosen";
  if (relic.requiresBank && grantedItems(relic).length > 0 && !mayReceiveItems(player, type, bankOpen)) return "needsBank";
  if (!canDeliver(player, relic)) return "noRoom";
  return "";
}

function unlock(player, tier, slot, { bankOpen = Common.core.Bank.isOpen(player) } = {}) {
  const type = Common.leagueOf(player);
  const reloaded = reloadedRefusal(player, type, tier, slot, bankOpen);
  if (reloaded !== null) {
    if (reloaded) {
      player.sendMessage(Common.message(reloaded, {}, type));
      return false;
    }
    // Live (rec 1135): the tier's selection_other set to the slot, the usual congratulations, the
    // repick varbits cleared; the tier's own pick stays as it is.
    const extra = Common.relic(type, tier, slot);
    player.setAttribute(Common.RELOADED_ATTRIBUTE, { tier, slot });
    present(player, type, Common.data.selectionOtherVarbits[tier], slot);
    grant(player, extra);
    announce(player, type, extra);
    sendRepick(player, type, false);
    Common.api.emitCustomEvent("league:relic-unlocked", { player, league: type, tier, slot, relic: extra.key, reloaded: true });
    return true;
  }
  const why = refusal(player, type, tier, slot, bankOpen);
  if (why) {
    player.sendMessage(Common.message(why, {}, type));
    return false;
  }
  const relic = Common.relic(type, tier, slot, Common.seasonOf(player));
  const carried = Common.canSpendCarry(player, tier);
  if (carried) player.setAttribute(Common.PRESTIGE_EXTRA_ATTRIBUTE, relic.key);
  else player.setAttribute(Common.RELICS_ATTRIBUTE, { ...Common.savedPicks(player), [tier]: relic.replaces ? relic.key : slot });
  const selections = carried ? Common.data.selectionOtherVarbits : Common.data.selectionVarbits;
  present(player, type, selections[tier], slot);
  grant(player, relic);
  announce(player, type, relic);
  if (Common.seasonOf(player) === Prestige.TYPE) {
    sendSelections(player);
    if (Common.canSpendCarry(player, tier)) player.sendMessage("Your unused permanent-tier pick can unlock another tier 9 relic.");
  }
  if (relic.key === Common.data.effects.reloaded?.key && holdsReloaded(type, Common.chosen(player))) offerRepick(player, type, tier);
  Common.api.emitCustomEvent("league:relic-unlocked", { player, league: type, tier, slot, relic: relic.key });
  return true;
}

/** Points crossing a tier's cost show the popup once, for each tier still open (capture 227/00070). */
function pointsChanged({ player, points, previous }) {
  const type = Common.leagueOf(player);
  if (type === null) return;
  const picks = Common.chosen(player);
  const popup = Common.data.notifications.relicAvailable;
  Common.catalog(type, Common.seasonOf(player)).tiers.forEach((tier, tierIndex) => {
    if (picks[tierIndex] !== undefined || tier.cost <= previous || tier.cost > points) return;
    if (Common.prestigeTierOwned(player, tierIndex)) {
      sendSelections(player);
      return;
    }
    Common.api.emitCustomEvent("notification:show", {
      player,
      title: popup.title,
      text: popup.text.replace("{tier}", String(tierIndex + 1)),
      colour: popup.colour,
      jingle: popup.jingle,
    });
  });
}

function login({ player }) {
  migrateChoices(player);
  migrateReplacements(player);
  const retired = Common.retiredRelics(Common.seasonOf(player));
  const removed = [];
  if (retired.length > 0) {
    const type = Common.leagueOf(player);
    const picks = { ...Common.savedPicks(player) };
    for (const [tier, slot] of Object.entries(picks)) {
      if (typeof slot !== "number") continue;
      const relic = Common.relic(type, Number(tier), slot);
      if (!retired.includes(relic?.key)) continue;
      delete picks[tier];
      removed.push({ tier: Number(tier) + 1, name: relic.name });
    }
    if (removed.length > 0) player.setAttribute(Common.RELICS_ATTRIBUTE, picks);
  }
  sendSelections(player);
  if (removed.length === 0) return;
  for (const { tier, name } of removed) {
    player.sendMessage(`Your Tier ${tier} ${name} choice was retired. Choose a new Tier ${tier} relic in the Leagues menu.`);
  }
  Common.api.emitCustomEvent("persistence:save", { player, reason: "league-retired-relic-pick" });
}

/** An opted-in replacement keeps its tier and prestige ownership without resetting other choices. */
function migrateReplacements(player) {
  const type = Common.leagueOf(player);
  if (type === null) return;
  const season = Common.seasonOf(player);
  const picks = { ...Common.savedPicks(player) };
  let permanent = [...Common.permanentKeys(player, season)];
  let changed = false;
  Common.catalog(type, season).tiers.forEach((tier, index) => tier.relics.forEach((relic, slot) => {
    if (!relic.migrate) return;
    const selected = picks[index] === slot + 1 || picks[index] === relic.replaces;
    const owned = permanent.includes(relic.replaces);
    if (!selected && !owned) return;
    if (selected) picks[index] = relic.key;
    if (owned) permanent = [...new Set(permanent.map(key => key === relic.replaces ? relic.key : key))];
    const previous = Common.catalog(type).tiers.flatMap(row => row.relics).find(row => row.key === relic.replaces);
    removeItems(player, new Set(grantedItems(previous)));
    if (!grantedItems(relic).every(id => Common.core.Bank.owns(player, id)) && canDeliver(player, relic)) grant(player, relic);
    player.sendMessage(`Your ${previous.name} relic has been replaced by ${relic.name}. Collect any missing relic items from the Sage.`);
    changed = true;
  }));
  if (!changed) return;
  player.setAttribute(Common.RELICS_ATTRIBUTE, picks);
  const prestige = Prestige.state(player, season);
  if (prestige.count > 0) player.setAttribute(Prestige.ATTRIBUTE, { ...prestige, relics: permanent });
  Common.api.emitCustomEvent("persistence:save", { player, reason: "league-relic-replacement" });
}

/** A versioned login migration: keep earned prestige, but reselect under the new tier order. */
function migrateChoices(player) {
  if (Common.seasonOf(player) !== Prestige.TYPE ||
      player.getAttribute(Prestige.CHOICE_VERSION_ATTRIBUTE) === Prestige.CHOICE_VERSION) return;
  const current = Prestige.state(player, Prestige.TYPE);
  if (player.getAttribute(Prestige.ATTRIBUTE) && current.count === 0) {
    player.sendMessage("Your prestige record could not be read. Ask the server owner before reclaiming relics.");
    return;
  }
  const hadChoices = Object.keys(Common.savedPicks(player)).length > 0 || current.count > 0;
  if (current.count > 0) player.setAttribute(Prestige.ATTRIBUTE, { count: current.count, relics: [] });
  player.setAttribute(Prestige.CHOICE_VERSION_ATTRIBUTE, Prestige.CHOICE_VERSION);
  reset(player, undefined, { removeItems: true });
  if (hadChoices) {
    player.sendMessage("League X now has nine relic tiers. Your relic choices have been reset; your other progress is kept.");
    if (current.count > 0) player.sendMessage(`Speak to the Sage about League X prestige to reclaim your ${current.count} permanent relic unlocks.`);
  }
}

/** `league:highest-tier` { player } -> tier: the highest tier index chosen (LeagueMode's XP rate reads it). */
function answerHighestTier(query) {
  if (!query?.player || Common.leagueOf(query.player) === null) return;
  // Never lowers another answer: a league without relic tiers (Shattered Relics) answers its own.
  query.tier = Math.max(query.tier ?? -1, Common.highestTier(query.player));
}

/** `league:has-relic` { player, relic: key } -> active: the character's league has that relic and chose it. */
function answerHasRelic(query) {
  if (!query) return;
  query.active = query.player ? Common.hasRelic(query.player, query.relic) : false;
}

/** `league:relics` { player } -> league, chosen (tier index -> slot). */
function answerRelics(query) {
  if (!query) return;
  const type = query.player ? Common.leagueOf(query.player) : null;
  query.league = type;
  query.chosen = type === null ? {} : { ...Common.chosen(query.player) };
  // Reloaded's extra pick, { tier, slot }, while it counts.
  query.extra = type !== null && Common.reloadedPick(query.player) ? { ...query.player.getAttribute(Common.RELOADED_ATTRIBUTE) } : null;
}

/**
 * Clear one tier or all tiers. Reloaded's extra pick goes with its tier or with Reloaded itself.
 * Keep granted items unless removal is requested, and refresh effects that cache state.
 */
function reset(player, tier, { removeItems = false } = {}) {
  const type = Common.leagueOf(player);
  const extra = player.getAttribute(Common.RELOADED_ATTRIBUTE);
  const picks = tier === undefined ? {} : { ...Common.savedPicks(player) };
  if (tier !== undefined && picks[tier] === undefined && extra?.tier !== tier) return false;
  delete picks[tier];
  player.setAttribute(Common.RELICS_ATTRIBUTE, picks);
  if (tier === undefined || tier === (Common.catalog(type, Common.seasonOf(player))?.tiers.length ?? 0) - 1) {
    player.setAttribute(Common.PRESTIGE_EXTRA_ATTRIBUTE, null);
  }
  if (tier === undefined || (extra && (extra.tier === tier || !holdsReloaded(type, Common.chosen(player))))) {
    player.setAttribute(Common.RELOADED_ATTRIBUTE, null);
  }
  if (removeItems) removeRelicItems(player, type);
  sendSelections(player);
  Common.api.emitCustomEvent("league:relics-reset", { player, league: type });
  Common.api.emitCustomEvent("persistence:save", { player, reason: "league-relic-reset" });
  return true;
}

/** Ordinary items a relic also hands out (Trailblazer Reloaded's rune pouch) keep their own death rule. */
const NOT_RELIC_ITEMS = new Set(["rune pouch"]);

/** Remove catalog relic tools, including copies left by earlier developer resets. */
function removeRelicItems(player, type) {
  const { ItemDefinition } = Common.core;
  const nameOf = id => String(ItemDefinition.forId(id)?.getName?.() ?? "").toLowerCase();
  // Include the base catalog so retired Infernal tools are removed during the nine-tier migration.
  const relics = [...Common.catalog(type, Common.seasonOf(player)).tiers, ...Common.catalog(type).tiers].flatMap(tier => tier.relics);
  const permanent = Common.permanentKeys(player);
  const retained = new Set(relics.filter(relic => permanent.includes(relic.key)).flatMap(grantedItems));
  const retainedNames = new Set([...retained].map(nameOf));
  const ids = new Set(relics.flatMap(grantedItems).filter(id => !retained.has(id) && !retainedNames.has(nameOf(id)) && !NOT_RELIC_ITEMS.has(nameOf(id))));
  removeItems(player, ids);
}

/** Remove obsolete relic tools from every carried, equipped and banked container. */
function removeItems(player, ids) {
  const nameOf = id => String(Common.core.ItemDefinition.forId(id)?.getName?.() ?? "").toLowerCase();
  const names = new Set([...ids].map(nameOf).filter(Boolean));
  const inventory = player.getInventory();
  const equipment = player.getEquipment();
  const changedContainers = [];
  for (const container of [inventory, equipment, ...bankTabs().map(tab => player.getBank(tab))]) {
    let changed = false;
    container.getItems().forEach((item, slot) => {
      if (item && (ids.has(item.getId()) || names.has(nameOf(item.getId())))) {
        container.deleteAtSlot(slot, item.getAmount(), false);
        changed = true;
      }
    });
    if (changed) changedContainers.push(container);
  }
  // A bank refresh can compact/reorder tabs: finish deleting before refreshing any of them.
  if (changedContainers.includes(inventory)) inventory.refreshItems();
  if (changedContainers.includes(equipment)) equipment.refreshItems();
  if (changedContainers.some(container => container !== inventory && container !== equipment)) player.getBank(0).refreshItems();
}

/**
 * A league's relic items are never lost on death (rsprox 1161, 1156: the Evil eye and the Arcane grimoire;
 * 1749: the Crystal of Echoes and the Clue compass, all beyond the kept count), so a grave never holds one
 * for the Leagues Tutor to hand out a second. Matched by name too: another form of the item is the same item.
 */
function keepRelicItem(event) {
  const type = Common.leagueOf(event.player);
  if (type === null || event.keep === false) return;
  const { ItemDefinition } = Common.core;
  const nameOf = (id) => String(ItemDefinition.forId(id)?.getName?.() ?? "").toLowerCase();
  const ids = Common.catalog(type, Common.seasonOf(event.player)).tiers.flatMap((tier) => tier.relics).flatMap(grantedItems);
  const id = event.item.getId();
  // Trailblazer League (2020)'s tools were destroyed on death (Wiki, Trailblazer pickaxe, Past appearances).
  if (Common.destroyedOnDeath(type, id)) {
    event.keep = false;
    return;
  }
  const name = nameOf(id);
  if (NOT_RELIC_ITEMS.has(name)) return;
  if (ids.includes(id) || (name !== "" && ids.some((granted) => nameOf(granted) === name))) event.keep = true;
}

module.exports = function attach(api) {
  api.onShouldKeepItemOnDeath(keepRelicItem);
  api.onCustomEvent("league:grant-relic", grantPerk);
  api.onCustomEvent("league:relic-items", perkItems);
  api.persistAttribute(Common.RELICS_ATTRIBUTE, {});
  api.persistAttribute(Common.RELOADED_ATTRIBUTE, null);
  api.persistAttribute(Common.PRESTIGE_EXTRA_ATTRIBUTE, null);
  api.persistAttribute(Prestige.CHOICE_VERSION_ATTRIBUTE, 0);
  api.onCustomEvent("league:login", login);
  api.onCustomEvent("league:points-changed", pointsChanged);
  api.onCustomEvent("league:highest-tier", answerHighestTier);
  api.onCustomEvent("league:has-relic", answerHasRelic);
  api.onCustomEvent("league:relics", answerRelics);
};

module.exports.unlock = unlock;
module.exports.reset = reset;
module.exports.refusal = refusal;
module.exports.reloadedRefusal = reloadedRefusal;
module.exports.uid = uid;
module.exports.grantedItems = grantedItems;
module.exports.sendSelections = sendSelections;
module.exports.migrateChoices = migrateChoices;
