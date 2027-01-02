/**
 * The relic interface (league_relics, 655), as captured: the side panel's View Relics opens it as
 * the main modal with the click events on its tier slots; a slot click records the relic viewed
 * (varbit league_relic_last_viewed = the clicked slot) and runs the client's redraw scripts;
 * the confirm button unlocks the viewed relic. Client script 3189 numbers the clickzones with one
 * running counter over the tiers' relics, so a slot is the relics of the tiers before it plus its
 * place in its own tier: Demonic Pacts' tier 7 holds two, so its tier 8 is slots 20-22 (rec 1135:
 * slot 19 views Reloaded, struct 1127; slot 22 Flask of Fervour, struct 6454).
 */
const Common = require("./Common.LeagueRelics");
const Unlock = require("./Unlock.LeagueRelics");

const { FLAG_OP1 } = require("../../interface/widgetGroup");
/** if_setevents IF_SCRIPT_TRIGGER (bit 23, as RSProx names it): the relic effect toggles' script triggers. */
const FLAG_SCRIPT_TRIGGER = 1 << 23;

/**
 * Players who opened the interface through View Relics: the slot they last viewed (-1 none) and
 * whether their bank was open then. The modal replaces the bank as the main interface, so a
 * relic that hands out an item is allowed on what was open when View Relics was clicked.
 */
const viewing = new WeakMap();

function ui() {
  return Common.data.interface;
}

/** The relic at clickzone `sub` of a catalog, as { tier (index), slot (1-based) }, or null past its last relic. */
function slotToRelic(catalog, sub, player) {
  const retired = player ? Common.retiredRelics(Common.seasonOf(player)) : [];
  let first = 0;
  for (let tier = 0; tier < (catalog?.tiers.length ?? 0); tier++) {
    const slots = catalog.tiers[tier].relics.flatMap((relic, index) => {
      const slot = index + 1;
      return retired.includes(relic.key) ? [] : [slot];
    });
    if (sub < first + slots.length) return { tier, slot: slots[sub - first] };
    first += slots.length;
  }
  return null;
}

function open({ player }) {
  const type = Common.leagueOf(player);
  if (type === null) return false;
  const { group, clickzones, clickzoneSlots, menuFrame, menuFrameSlots } = ui();
  // Read before the modal replaces the bank as the main interface.
  const bankOpen = Common.core.Bank.isOpen(player);
  Common.api.emitCustomEvent("league:send-content", { player });
  if (Common.permanentKeys(player).length > 0) Unlock.sendSelections(player);
  Common.api.emitCustomEvent("league:modal-opening", { player, group });
  const sender = player.getPacketSender();
  sender.sendInterfaceScript(ui().modalSize[0], ui().modalSize[1]);
  sender.sendInterface(group);
  const slots = Common.catalog(type, Common.seasonOf(player)).tiers.flatMap(tier => tier.relics).filter(relic => Common.canPick(player, relic)).length;
  sender.sendInterfaceFlagsRange(Unlock.uid(group, clickzones), clickzoneSlots[0], Math.max(clickzoneSlots[1], slots - 1), FLAG_OP1);
  sender.sendInterfaceFlagsRange(Unlock.uid(group, menuFrame), menuFrameSlots[0], menuFrameSlots[1], FLAG_OP1);
  sender.sendInterfaceFlagsRange(Unlock.uid(group, ui().toggles), -1, -1, FLAG_SCRIPT_TRIGGER);
  viewing.set(player, { relic: null, bankOpen });
  return true;
}

/**
 * What the relic is to the viewer, as 3193 takes it (the interface data's `viewStates`): their own (the tier's pick,
 * or Reloaded's), another of a chosen tier, one Reloaded's unused extra pick may take (rec 1135),
 * out of reach of their points, or theirs to choose.
 */
function viewState(player, type, tier, relicSlot, relic, cost) {
  const states = ui().viewStates;
  const picked = Common.chosen(player)[tier];
  const reloaded = Common.reloadedPick(player, type);
  if (picked === relicSlot || reloaded === relic || Common.permanentKeys(player).includes(relic.key) ||
      Common.prestigeExtra(player, type)?.relic === relic) return states.unlocked;
  if (picked !== undefined) {
    if (Common.canSpendCarry(player, tier)) return states.repick;
    // Reloaded's extra pick may still take it: chosen tiers stay open to that one choice.
    const reloadedWhy = Unlock.reloadedRefusal(player, type, tier, relicSlot, true);
    return reloadedWhy === null || reloadedWhy === "alreadyChosen" ? states.tierTaken : states.repick;
  }
  if (Common.points(player) < cost) return states.locked;
  return states.available;
}

function view({ player, slot }) {
  const type = Common.leagueOf(player);
  const index = Number(slot);
  const state = viewing.get(player);
  if (type === null || !state || !Number.isInteger(index) || index < 0) return false;
  const catalog = Common.catalog(type, Common.seasonOf(player));
  const at = slotToRelic(catalog, index, player);
  if (!at) return false;
  const { tier, slot: relicSlot } = at;
  const { group, viewScript, viewScriptComponents, toggleScript, toggleScriptComponents } = ui();
  const structs = Common.structIds(type, tier, relicSlot, Common.seasonOf(player));
  const sender = player.getPacketSender();
  state.relic = at;
  sender.sendVarbit(Common.data.lastViewedVarbit, index);
  // This cache's script takes the relic's description and the tier's passive text after the structs.
  const { relics, passive, cost } = catalog.tiers[tier];
  const relic = relics[relicSlot - 1];
  sender.sendInterfaceScript(viewScript, [
    ...viewScriptComponents.map((child) => Unlock.uid(group, child)),
    viewState(player, type, tier, relicSlot, relic, cost),
    structs.relicStruct,
    structs.passiveStruct,
    String(relic.description ?? ""),
    String(passive ?? ""),
  ]);
  sender.sendInterfaceScript(toggleScript, [...toggleScriptComponents.map((child) => Unlock.uid(group, child)), 0, 1]);
  return true;
}

function confirm({ player }) {
  const state = viewing.get(player);
  if (!state) return false;
  if (player.getInterfaceId() !== ui().group) {
    // The modal is gone (closed, or walked away from): the click is stale.
    viewing.delete(player);
    return false;
  }
  if (!state.relic) {
    player.sendMessage(Common.message("selectFirst"));
    return true;
  }
  // The bank counts while the player is still banking behind the modal (closing it resets the status).
  const bankOpen = state.bankOpen && player.getStatus() === Common.core.PlayerStatus.BANKING;
  const { tier, slot } = state.relic;
  if (Unlock.unlock(player, tier, slot, { bankOpen })) viewing.delete(player);
  return true;
}

module.exports = function attach(api) {
  const { group, openButton, clickzones, confirm: confirmChild } = ui();
  // A locked player (mid-teleport, on an obstacle) is told to finish first, and nothing opens.
  api.refuseWhileBusy(Unlock.uid(openButton[0], openButton[1]));
  api.onInterfaceActionButton(Unlock.uid(openButton[0], openButton[1]), open);
  api.onInterfaceActionButton(Unlock.uid(group, clickzones), view);
  api.onInterfaceActionButton(Unlock.uid(group, confirmChild), confirm);
};

module.exports.slotToRelic = slotToRelic;
module.exports.open = open;
