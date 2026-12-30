const assert = require("node:assert/strict");
const { before, after, test } = require("node:test");
require("./helpers/clean-hook-log.cjs");
const h = require("./quest-capture-harness.cjs");
const { acrossPrestige } = require("../plugins/modes/league/QuestRewards.LeagueMode");
const Prestige = require("../plugins/modes/league/PrestigeState.LeagueMode");

const RELLEKKA = [2644, 3709, 0];
const MORD_TILE = [2644, 3710, 0];
const ISLES = "the_fremennik_isles";

before(async () => {
  h.key = "cooks_assistant";
  await h.setup([RELLEKKA], { definitions: true });
});
after(() => h.teardown());

function actor(t) {
  const f = h.actor(t, { at: RELLEKKA, done: [] });
  f.player.setProfile("league-x");
  f.player.setAttribute("league:type", Prestige.TYPE);
  return f;
}

function setLevel(player, skill, level) {
  const manager = player.getSkillManager();
  manager.setMaxLevels(skill, level);
  manager.setCurrentLevel(skill, level, false);
}

test("the quest starter reissues a manual quest's XP and item once and reports the current-run requirements", async (t) => {
  const original = actor(t);
  const trials = h.quest("fremennik_trials");
  const isles = h.quest(ISLES);
  trials.complete(original.player, { experience: false, scroll: false });
  isles.complete(original.player, { scroll: false });
  h.quest("druidic_ritual").complete(original.player, { source: "admin", scroll: false });
  const { PlayerSave, Skill, ItemIdentifiers, GameConstants, Location, Inventory, Item } = h.core;
  const reset = PlayerSave.fromPlayer(original.player);
  const carry = acrossPrestige(original.player, reset.attributes);
  assert.equal(carry["quest.points"], isles.questPoints);
  assert.equal(carry[h.QuestRuntime.stageAttribute(trials.key)], undefined);
  assert.equal(carry[h.QuestRuntime.stageAttribute("druidic_ritual")], undefined);
  reset.resetProgress(new Location(...RELLEKKA), new Inventory(original.player).resetItems().getCopiedItems(), new Map(), {
    ...carry, "league:type": Prestige.TYPE, [Prestige.ATTRIBUTE]: { count: 1, relics: ["endless-harvest"] },
  });

  const f = actor(t);
  reset.applyToPlayer(f.player);
  assert.equal(isles.isComplete(f.player), true);
  assert.equal(trials.isComplete(f.player), false);
  const npc = h.spawn(f, 1900, MORD_TILE);
  const claimLabel = "Claim rewards for The Fremennik Isles";
  await h.talk(f, npc);
  await h.choose(f, claimLabel);
  const blocked = await h.converse(f, async () => {});
  assert.ok(blocked.some(line => line.includes("Agility") && line.includes("40")));
  assert.ok(blocked.some(line => line.includes("Construction") && line.includes("20")));
  assert.ok(blocked.some(line => line.includes("Fremennik Trials")));
  assert.equal(f.player.getInventory().getAmount(ItemIdentifiers.HELM_OF_NEITIZNOT), 0);

  trials.complete(f.player, { experience: false, scroll: false });
  setLevel(f.player, Skill.AGILITY, 40);
  setLevel(f.player, Skill.CONSTRUCTION, 20);
  let saved;
  t.mock.method(GameConstants.PLAYER_PERSISTENCE, "save", (player, reason) => {
    if (reason === "league-x-quest-rewards") saved = PlayerSave.fromPlayer(player);
  });
  const manager = f.player.getSkillManager();
  const attackBefore = manager.getExperience(Skill.ATTACK);
  const qpBefore = f.player.getAttribute("quest.points");
  const chooseAttack = async () => {
    await h.talk(f, npc);
    await h.choose(f, claimLabel);
    await h.choose(f, "Attack");
    await h.choose(f, "Attack");
  };
  const inventory = f.player.getInventory();
  inventory.add(new Item(ItemIdentifiers.BRONZE_DAGGER, 28), false);
  assert.equal(inventory.getFreeSlots(), 0);
  await chooseAttack();
  assert.ok(f.messages.some(({ text }) => text.includes("Make room")));
  assert.equal(manager.getExperience(Skill.ATTACK), attackBefore);
  assert.equal(saved, undefined);
  inventory.resetItems();
  await chooseAttack();
  assert.equal(f.player.getInventory().getAmount(ItemIdentifiers.HELM_OF_NEITIZNOT), 1, JSON.stringify(f.messages.slice(-6)));
  assert.equal(manager.getExperience(Skill.ATTACK) - attackBefore, 20000 * GameConstants.EXPERIENCE_MULTIPLIER * 6);
  assert.equal(f.player.getAttribute("quest.points"), qpBefore);
  assert.ok(saved, "the payout and claim marker use one save");

  const reloaded = actor(t);
  saved.applyToPlayer(reloaded.player);
  const mord = h.spawn(reloaded, 1900, MORD_TILE);
  await h.talk(reloaded, mord);
  assert.notEqual(h.shown(reloaded)?.title, "Prestige quest rewards");
  assert.equal(reloaded.player.getInventory().getAmount(ItemIdentifiers.HELM_OF_NEITIZNOT), 1);
});
