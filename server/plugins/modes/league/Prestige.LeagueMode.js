"use strict";

const Common = require("./Common.LeagueMode");
const Prestige = require("./PrestigeState.LeagueMode");
const QuestRewards = require("./QuestRewards.LeagueMode");
const PermanentAreas = require("../leagueareas/PermanentState.LeagueAreaUnlocks");
const Relics = require("../leaguerelics/Common.LeagueRelics");
const RelicUnlock = require("../leaguerelics/Unlock.LeagueRelics");
const Tutorial = require("../../areas/tutorialisland/Common.TutorialIsland");
const { starterBank } = require("./StarterKit.LeagueMode");
const POUCHES = [
  [/rune pouch/i, "rune-pouch:runes"],
  [/bolt pouch/i, "bolt-pouch:bolts"],
  [/dizana.s quiver/i, "dizanas-quiver"],
  [/coal bag/i, "coal-bag:coal"],
];
const committing = new WeakSet();
const previousRunDrops = new WeakMap();
const PLAYER_PREFERENCES = new Set([
  "appearance:pronouns",
  "bank:custom-quantity", "bank:insert-mode", "bank:note-withdrawal", "bank:placeholders", "bank:quantity-mode",
  "chat.filters", "client-layout-root", "client-layout317", "side-channels:tab", "teleports:favourites", "xp-drops:enabled",
]);

function keepAcrossPrestige(key) {
  if (key === PermanentAreas.ATTRIBUTE) return true;
  return PLAYER_PREFERENCES.has(key) || /^keybind_\d+$/.test(key) ||
    ["account-summary:", "bank-pin:", "settings:"].some(prefix => key.startsWith(prefix));
}

function skills() {
  const { Skill } = Common.core;
  return Skill.values().filter(skill => skill !== Skill.SAILING);
}

function requirements(player, goal) {
  const result = [];
  const points = Relics.points(player);
  result.push(["League points", points, goal.points]);
  if (goal.total || goal.base || goal.maxed) {
    const manager = player.getSkillManager();
    const levels = skills().map(skill => manager.getMaxLevel(skill));
    if (goal.total) result.push(["Total level", levels.reduce((sum, level) => sum + level, 0), goal.total]);
    if (goal.base) result.push(["Lowest skill", Math.min(...levels), goal.base]);
    if (goal.maxed) result.push(["Level 99 skills", levels.filter(level => level >= 99).length, goal.maxed]);
  }
  if (goal.allEchoes) {
    const query = { player, kills: {} };
    Common.api.emitCustomEvent("echo-boss:progress", query);
    const bosses = Object.keys(Common.league(Prestige.TYPE).echoBosses);
    result.push(["Different Echo encounters defeated", bosses.filter(boss => query.kills[boss] >= 1).length, bosses.length]);
  }
  return result;
}

function options(player, current) {
  const { tiers } = Relics.catalog(Common.leagueOf(player), Prestige.TYPE);
  return tiers[current.relics.length % tiers.length].relics.filter(relic =>
    Relics.canPick(player, relic) && !current.relics.includes(relic.key));
}

function nonempty(value) {
  if (typeof value === "number") return value > 0;
  if (Array.isArray(value)) return value.some(nonempty);
  if (!value || typeof value !== "object") return false;
  if ("amount" in value) return value.amount > 0;
  return Object.values(value).some(nonempty);
}

function loaded(player, item) {
  const query = { player, item, contents: [], handled: false };
  Common.api.emitCustomEvent("storage:contents", query);
  return query.contents.some(entry => entry.amount > 0) ||
    nonempty(item.getMetaValue("farming:stored")) ||
    nonempty(item.getMetaValue("lootKey")?.items) ||
    POUCHES.some(([name, attribute]) => name.test(item.getDefinition().getName()) && nonempty(player.getAttribute(attribute)));
}

function inventoryFor(player, next) {
  if (player.getEquipment().getValidItems().length > 0) return { error: "Unequip everything before prestiging." };
  const backpack = player.getInventory().getValidItems();
  const query = { player, items: backpack };
  Common.api.emitCustomEvent("league:prestige-inventory", query);
  const items = query.items;
  if (items.some(item => item.getDefinition().isNoted())) {
    return { error: "You cannot keep noted items when prestiging. Unnote them or put them away." };
  }
  if (items.length > next) {
    const slots = next === 1 ? "slot" : "slots";
    return { error: `Bring at most ${next} occupied backpack ${slots}. Full stacks count as one slot.` };
  }
  const container = items.find(item => loaded(player, item));
  if (container) return { error: `Empty your ${container.getDefinition().getName()} before prestiging.` };
  const fingerprint = JSON.stringify(backpack.map(item => [item.getId(), item.getAmount(), item.getMeta()]));
  return { items, fingerprint };
}

function saveReset(player, items, current, relic) {
  const { PlayerSave, Location, GameConstants, Inventory } = Common.core;
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  const original = PlayerSave.fromPlayer(player);
  const inventory = new Inventory(player).resetItems();
  items.forEach((item, slot) => inventory.setItem(slot, item.clone()));
  const banks = new Map([[0, starterBank(Common.api)]]);
  const retained = Object.fromEntries(Object.entries(original.attributes).filter(([key]) => keepAcrossPrestige(key)));
  Common.api.emitCustomEvent("league:prestige-bank-preferences", { attributes: original.attributes, retained });
  Common.api.emitCustomEvent("league:prestige-reset", {
    player, attributes: original.attributes, retained, banks,
    inventory: original.getInventory(), previousBanks: original.getBanks(),
  });
  const next = current.count + 1;
  original.resetProgress(new Location(3222, 3218, 0), inventory.getCopiedItems(), banks, {
    ...retained,
    ...QuestRewards.acrossPrestige(player, original.attributes),
    [Common.LEAGUE_TYPE_ATTRIBUTE]: Prestige.TYPE,
    [Prestige.ATTRIBUTE]: { count: next, relics: [...current.relics, relic.key] },
    [Prestige.CHOICE_VERSION_ATTRIBUTE]: Prestige.CHOICE_VERSION,
    [Tutorial.PROGRESS_ATTRIBUTE]: Tutorial.STEP.COMPLETED,
    [Tutorial.BANK_COINS_ATTRIBUTE]: true,
  });

  // The first trainable herb requires level 3; resetting to level 1 soft-locks Herblore.
  const herblore = Common.core.Skill.HERBLORE.getIndex();
  const skills = original.getSkills();
  skills.level[herblore] = skills.maxLevel[herblore] = 3;
  skills.experience[herblore] = Common.core.SkillManager.getExperienceForLevel(3);

  // The logout save uses the same snapshot, so an old live inventory cannot overwrite it.
  PlayerSave.saveAs(player, original);
  try {
    persistence.checkSave(player);
    persistence.save(player, "league-x-prestige");
  } catch (error) {
    PlayerSave.saveAs(player, null);
    throw error;
  }
}

function repairStartingHerblore({ player, leagueType }) {
  if (Prestige.state(player, leagueType).count === 0) return;
  const { Skill, SkillManager } = Common.core;
  const skills = player.getSkillManager();
  if (skills.getMaxLevel(Skill.HERBLORE) >= 3) return;
  skills.setExperiences(Skill.HERBLORE,
    Math.max(skills.getExperience(Skill.HERBLORE), SkillManager.getExperienceForLevel(3)), false);
  skills.setMaxLevels(Skill.HERBLORE, 3, false);
  skills.setCurrentLevels(Skill.HERBLORE, 3, true);
}

function atSage(player, npc) {
  const { PlayerStatus } = Common.core;
  return Common.leagueTypeOf(player) === Prestige.TYPE && player.isRegistered() && !player.hasLeftWorld() &&
    player.getHitpoints() > 0 && !player.isLocked() &&
    player.getStatus() !== PlayerStatus.TRADING && player.getStatus() !== PlayerStatus.DUELING &&
    !player.getPrivateArea() && npc.isRegistered() &&
    player.getLocation().getZ() === npc.getLocation().getZ() &&
    player.getLocation().isWithinDistance(npc.getLocation(), 3);
}

function canUseSage(player, npc) {
  return atSage(player, npc) && !committing.has(player);
}

function retireDrops(player, previousPrestige) {
  const { ItemOnGroundManager, GameConstants } = Common.core;
  const username = player.getUsername().toLowerCase();
  const drops = ItemOnGroundManager.ownedBy(username);
  for (const item of drops) previousRunDrops.set(item, { username, prestige: previousPrestige });
  // Preserve the old run's floor items if the writer fails. A player whose new save is
  // already visible during a reconnect also cannot reclaim them while the write settles.
  void GameConstants.PLAYER_PERSISTENCE.flush(player).then(() => {
    for (const item of drops) {
      if (!item.isPendingRemoval()) ItemOnGroundManager.deregister(item);
    }
  }).catch(error => Common.api.log(`League X prestige save is still pending for ${username}: ${error.message}`));
}

function refusePreviousRunDrop(request) {
  const previous = previousRunDrops.get(request.groundItem);
  if (!previous || Common.leagueTypeOf(request.player) !== Prestige.TYPE ||
      request.player.getUsername().toLowerCase() !== previous.username ||
      Prestige.state(request.player, Prestige.TYPE).count <= previous.prestige) return;
  request.allow = false;
  request.player.sendMessage("That item is from before your last prestige.");
}

function closeWithMessage(player, message) {
  player.getPacketSender().closeChatForPlayerAction();
  player.sendMessage(message);
}

function confirm(player, npc, expected, relic, fingerprint) {
  if (!canUseSage(player, npc)) return;
  const refusal = player.logoutRefusal();
  if (refusal) return player.sendMessage(refusal);
  const current = Prestige.state(player, Prestige.TYPE);
  const goal = Prestige.GOALS[current.count];
  if (current.count !== expected || current.relics.length !== current.count || !goal || !options(player, current).includes(relic) ||
      requirements(player, goal).some(([, have, need]) => have < need)) return;
  const kept = inventoryFor(player, current.count + 1);
  if (kept.error) return closeWithMessage(player, kept.error);
  if (kept.fingerprint !== fingerprint) return closeWithMessage(player, "Your backpack changed. Review your prestige again with the Sage.");
  committing.add(player);
  try {
    saveReset(player, kept.items, current, relic);
  } catch (error) {
    committing.delete(player);
    Common.api.log(`League X prestige could not be saved for ${player.getUsername()}: ${error.message}`);
    return player.sendMessage("Your prestige could not be saved. Speak to the Sage to try again.");
  }

  try {
    retireDrops(player, current.count);
    player.sendMessage(`Prestige ${current.count + 1} confirmed with ${relic.name}. Log back in to start your new run.`);
  } finally {
    player.requestLogout();
  }
}

function menu(player, title, choices, action, chain = new Common.core.DialogueChainBuilder()) {
  const manager = player.getDialogueManager();
  const option = new Common.core.OptionDialogue(chain.getDialogues().size, { executeOption: (index) => {
    if (manager.getCurrent() !== option) return;
    action(index - 1);
  } }, ...choices).setTitle(title);
  manager.startDialogues(chain.add(option));
}

function review(player, npc, current, relic) {
  if (!atSage(player, npc)) return;
  const next = current.count + 1;
  const kept = inventoryFor(player, next);
  if (kept.error) return closeWithMessage(player, kept.error);
  const chain = new Common.core.DialogueChainBuilder();
  const lines = kept.items.map(item => `${item.getAmount().toLocaleString("en-US")} × ${item.getDefinition().getName()}`);
  for (let start = 0; start < lines.length; start += 4) {
    chain.add(new Common.core.StatementDialogue(start / 4, lines.slice(start, start + 4).join("<br>")));
  }
  if (QuestRewards.hasUntrackedCompletions(player)) {
    chain.add(new Common.core.StatementDialogue(chain.getDialogues().size,
      "Some of your completed quests have no manual completion record. Their completion will reset with this prestige."));
  }
  chain.add(new Common.core.StatementDialogue(chain.getDialogues().size,
    `Prestige ${next} permanently unlocks ${relic.name} and adds +1x XP.<br>` +
    `Keep ${lines.length} backpack slots, your pets and recorded manual quest completions.<br>` +
    "Inventory and bank pets go to your new bank without using keep slots. Other items and current-run progress reset."));
  menu(player, `Reset your League X character for Prestige ${next}?`, ["Cancel.", "Prestige and reset my character."], index => {
    if (index === 1) confirm(player, npc, current.count, relic, kept.fingerprint);
  }, chain);
}

function choose(player, npc, current) {
  if (!atSage(player, npc)) return;
  const relics = options(player, current);
  const choices = relics.map(relic => relic.name);
  menu(player, "Choose a permanent relic", [...choices, "Cancel."], index => {
    if (relics[index]) review(player, npc, current, relics[index]);
  });
}

/** Redeem one already-earned prestige selection. No character reset, point cost or new prestige. */
function reclaim(player, npc) {
  if (!canUseSage(player, npc)) return;
  const current = Prestige.state(player, Prestige.TYPE);
  if (current.relics.length >= current.count) return;
  const relics = options(player, current);
  const number = current.relics.length + 1;
  const tier = (number - 1) % Relics.catalog(Common.leagueOf(player), Prestige.TYPE).tiers.length + 1;
  menu(player, `Reclaim permanent relic ${number}/${current.count} (Tier ${tier})`, [...relics.map(relic => relic.name), "Cancel."], index => {
    const relic = relics[index];
    if (!relic || !canUseSage(player, npc)) return;
    menu(player, `Permanently unlock ${relic.name}?`, ["Confirm permanent unlock.", "Cancel."], confirmIndex => {
      if (confirmIndex !== 0 || !canUseSage(player, npc)) return;
      const live = Prestige.state(player, Prestige.TYPE);
      if (live.count !== current.count || live.relics.length !== current.relics.length ||
          !options(player, live).includes(relic)) return;
      player.setAttribute(Prestige.ATTRIBUTE, { count: live.count, relics: [...live.relics, relic.key] });
      const tierIndex = tier - 1;
      const row = Relics.catalog(Common.leagueOf(player), Prestige.TYPE).tiers[tierIndex];
      if (row.relics[Relics.chosen(player)[tierIndex] - 1]?.key === relic.key) {
        const picks = { ...Relics.savedPicks(player) };
        delete picks[tierIndex];
        player.setAttribute(Relics.RELICS_ATTRIBUTE, picks);
      }
      RelicUnlock.sendSelections(player);
      Common.api.emitCustomEvent("league:relic-unlocked", { player, league: Common.leagueOf(player), relic: relic.key });
      Common.api.emitCustomEvent("persistence:save", { player, reason: "league-x-permanent-relic-reclaim" });
      player.sendMessage(`${relic.name} is permanently unlocked again. Ask the Sage for any missing relic items.`);
      if (number < live.count) reclaim(player, npc);
      else closeWithMessage(player, "All your permanent relic unlocks have been reclaimed.");
    });
  });
}

function open({ player, npc }) {
  if (!canUseSage(player, npc)) return;
  const current = Prestige.state(player, Prestige.TYPE);
  if (player.getAttribute(Prestige.ATTRIBUTE) && current.count === 0) {
    return player.sendMessage("Your prestige record could not be read. Ask the server owner before resetting.");
  }
  const goal = Prestige.GOALS[current.count];
  const progress = goal ? requirements(player, goal) : [];
  const complete = goal && progress.every(([, have, need]) => have >= need);
  const report = progress.map(([label, have, need]) => `${label}: ${have.toLocaleString("en-US")} / ${need.toLocaleString("en-US")}`);
  const chain = new Common.core.DialogueChainBuilder();
  chain.add(new Common.core.StatementDialogue(0, goal
    ? `Prestige ${current.count + 1}<br>${report.join("<br>")}`
    : `You have reached Prestige ${Prestige.GOALS.length}. Reach tier 9 again to finish your relic collection.`));
  if (goal) {
    chain.add(new Common.core.StatementDialogue(1,
      `Bring up to ${current.count + 1} occupied backpack slots. Full stacks count as one slot.<br>No noted items. Unequip everything and empty any containers you want to keep.`));
  }
  const choices = ["Show my permanent relics.", "Close."];
  const pending = current.relics.length < current.count;
  if (pending) {
    chain.add(new Common.core.StatementDialogue(chain.getDialogues().size,
      `You have ${current.count - current.relics.length} permanent relic unlocks to reclaim. Your prestige and other progress are kept.`));
    choices.push("Reclaim my permanent relic unlocks.");
  } else if (complete) choices.push("Choose a relic and review my prestige.");
  menu(player, "League X prestige", choices, index => {
    if (index === 0) {
      const names = Relics.catalog(Common.leagueOf(player), Prestige.TYPE).tiers.flatMap(tier => tier.relics)
        .filter(relic => current.relics.includes(relic.key)).map(relic => relic.name);
      const list = new Common.core.DialogueChainBuilder();
      for (let start = 0; start < names.length; start += 3) {
        list.add(new Common.core.StatementDialogue(start / 3, `Permanent relics<br>${names.slice(start, start + 3).join("<br>")}`));
      }
      if (names.length === 0) list.add(new Common.core.StatementDialogue(0, "You have no permanent relics yet."));
      player.getDialogueManager().startDialogues(list);
    }
    if (index !== 2 || (!complete && !pending)) return;
    const resume = () => pending ? reclaim(player, npc) : choose(player, npc, current);
    const guard = { player, feature: "league-prestige", resume, locked: false };
    Common.api.emitCustomEvent("bank-pin:guard", guard);
    if (!guard.locked) resume();
  }, chain);
}

function showRate({ player }) {
  if (Common.leagueTypeOf(player) !== Prestige.TYPE) {
    player.sendMessage("The rate command is available in League X.");
    return;
  }
  const { SkillManager, GameConstants, PluginManager } = Common.core;
  const prestige = Prestige.state(player, Prestige.TYPE).count;
  const league = Common.xpMultiplier(player) - prestige;
  const world = GameConstants.EXPERIENCE_MULTIPLIER;
  const groups = new Map();
  const locked = player.getAttribute(SkillManager.XP_LOCKED_ATTRIBUTE) === true;
  const includedSkills = skills();
  for (const skill of includedSkills) {
    const gate = PluginManager.emitCanGainExperience(player, skill, 1, true);
    const rate = locked || gate.allow === false ? 0 : world * gate.multiplier;
    if (!groups.has(rate)) groups.set(rate, []);
    groups.get(rate).push(skill.getName());
  }
  player.sendMessage(`League X XP: ${league}x league + ${prestige}x prestige, on a ${world}x world.`);
  for (const [rate, names] of groups) {
    const label = names.length === includedSkills.length ? "All League X skills" : names.join(", ");
    player.sendMessage(`${label}: ${Number(rate.toFixed(4))}x total XP.`);
  }
}

module.exports = function attach(api) {
  api.persistAttribute(Prestige.ATTRIBUTE, null);
  api.onCustomEvent("league:login", repairStartingHerblore);
  api.onCustomEvent("league-x:prestige-open", open);
  api.onCustomEvent("ground-items:take", refusePreviousRunDrop);
  api.registerCommand("rate", showRate, api.core.PlayerRights.NONE, "Show your effective League X XP rate");
};

Object.assign(module.exports, { requirements, options, inventoryFor, canUseSage });
