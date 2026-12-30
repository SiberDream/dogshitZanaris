/**
 * Clue Compass (https://oldschool.runescape.wiki/w/Clue_Compass), Raging Echoes' tier 3 relic:
 * the clue compass teleports to any STASH unit (built or not) and to Falo the Bard; Current-step
 * goes to where the clue read last leads (not a step that asks for a kill); Last-destination
 * repeats the last; all in unlocked areas, from any Wilderness level. Used on Falo, it is the
 * item he asks for (Wiki). Not here: the Wiki's three Varlamore units left out near the Twilight
 * Temple (this server's units all count); beginner clues' steps (their trails are kept apart);
 * a hot-cold step (ours: its spot is the puzzle).
 */
const Common = require("./Common.LeagueRelics");
const Teleports = require("./Teleports.LeagueRelics");
const Window = require("./TeleportWindow.LeagueRelics");

const KEY = "clue-compass";
const ITEM_KEYS = ["CLUE_COMPASS", "CLUE_COMPASS_2"];
const TIERS = ["beginner", "easy", "medium", "hard", "elite", "master"];

let core;
let effect;

function active(player) {
  return Common.effectActive(player, effect);
}

function falo() {
  const spawn = Teleports.spawnsNamed("Falo the Bard")[0];
  return spawn ? { label: "Falo the Bard", location: new core.Location(spawn.x, spawn.y, spawn.level ?? 0) } : null;
}

function stashGroups() {
  const units = Teleports.ask("treasure-trails:stashes");
  const byTier = TIERS.map((tier) => [tier, units.filter((unit) => unit.tier === tier)]).filter(([, list]) => list.length > 0);
  return byTier.map(([tier, list]) => [`${tier[0].toUpperCase()}${tier.slice(1)} STASH units`, list.map((unit, index) => ({
      label: Common.message("stashUnit", { tier, number: index + 1, x: unit.location.x, y: unit.location.y }),
      location: new core.Location(unit.location.x, unit.location.y, unit.location.z ?? 0),
      clue: unit.clue,
  }))]);
}

function stashes(player) {
  const groups = stashGroups();
  const bard = falo();
  if (Window.enabled(player)) {
    const shortcuts = [{ label: "Current clue step", choose: () => currentStep(player) }];
    if (player.getAttribute(Teleports.lastAttribute(KEY))) {
      shortcuts.push({ label: "Last destination", choose: () => Teleports.goLast(player, KEY) });
    }
    if (bard) shortcuts.push({ ...bard, choose: () => Teleports.go(player, KEY, bard) });
    const destinations = groups.map(([tier, entries]) => [tier, entries.map(entry => {
      const clue = entry.clue?.replace(/<[^>]*>/g, " ").replace(/\s+/g, " ").trim();
      const firstSentence = clue?.split(/[.!?](?:\s|$)/, 1)[0];
      const label = firstSentence?.length > 56 ? `${firstSentence.slice(0, 53)}...` : firstSentence;
      return { ...entry, label: label || entry.label, terms: `${entry.label} ${clue ?? ""}`, choose: () => Teleports.go(player, KEY, entry) };
    })]);
    Window.open(player, "Clue Compass", [[null, shortcuts], ...destinations], active, ITEM_KEYS);
    return;
  }
  const entries = groups.map(([tier, destinations]) => [tier,
    () => Teleports.destinations(player, KEY, Common.message("stashTitle"), destinations)]);
  if (bard) entries.push([bard.label, () => Teleports.go(player, KEY, bard)]);
  Teleports.menu(player, Common.message("clueCompassTitle"), entries);
}

function currentStep(player) {
  const step = { player, location: null, target: null, family: null };
  Common.api.emitCustomEvent("treasure-trails:current-step", step);
  if (!step.location) {
    player.sendMessage(Common.message("noClueStep"));
    return;
  }
  // A hot-cold step's spot is the puzzle itself (ours: the compass does not give it away).
  if (step.target === "kill" || step.family === "hotcold") {
    // An item box with the compass, as recorded (rsprox 1768 tick 611: objectbox 193, item 30363, "Click here to continue").
    player.getDialogueManager().startDialogues(new core.DialogueChainBuilder()
      .add(new core.ItemStatementDialogue(0, core.ItemIdentifiers.CLUE_COMPASS, Common.message(step.target === "kill" ? "clueStepKill" : "clueStepHidden"))));
    return;
  }
  const { x, y, z } = step.location;
  Teleports.go(player, KEY, { label: "Current step", location: new core.Location(x, y, z ?? 0), exact: step.exact });
}

function faloItem(request) {
  if (request.kind === "falo" && request.itemId === core.ItemIdentifiers.CLUE_COMPASS && active(request.player)) request.waived = true;
}

/** An option's handler for the relic's owner; anyone else's click goes on to the game's own (false). */
function only(fn) {
  return (event) => {
    if (!active(event.player)) return false;
    event.handled = true;
    fn(event.player);
  };
}

module.exports = function attach(api) {
  core = api.core;
  effect = Common.data.effects.clueCompass;
  api.persistAttribute(Teleports.lastAttribute(KEY), null);
  api.onItemAction(effect.toolName, {
    Teleport: only(stashes),
    "Current-step": only(currentStep),
    "Last-destination": only((player) => Teleports.goLast(player, KEY)),
  });
  api.onCustomEvent("treasure-trails:requirement-waived", faloItem);
};
