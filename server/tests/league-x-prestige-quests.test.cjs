const assert = require("node:assert/strict");
const { before, after, test } = require("node:test");
require("./helpers/clean-hook-log.cjs");
const h = require("./quest-capture-harness.cjs");
const { acrossPrestige } = require("../plugins/modes/league/QuestRewards.LeagueMode");
const Prestige = require("../plugins/modes/league/PrestigeState.LeagueMode");

const RELLEKKA = [2644, 3709, 0];
const MORD_TILE = [2644, 3710, 0];
const ISLES = "the_fremennik_isles";
const DUKE_TILE = [3212, 3220, 1];
const MANUAL_QUESTS = "league-x:manual-quests";

before(async () => {
  h.key = "cooks_assistant";
  await h.setup([RELLEKKA, DUKE_TILE], { definitions: true });
});
after(() => h.teardown());

function actor(t, at = RELLEKKA) {
  const f = h.actor(t, { at, done: [] });
  f.player.setProfile("league-x");
  f.player.setAttribute("league:type", Prestige.TYPE);
  return f;
}

for (const completion of ["new completion", "legacy save with captured XP", "legacy save without captured XP"]) {
  test(`Rune Mysteries rewards pay once after prestige (${completion})`, async (t) => {
    const { GameConstants, ItemIdentifiers, NpcIdentifiers, Skill, SkillManager } = h.core;
    const f = actor(t, [3212, 3221, 1]);
    const { player } = f;
    const quest = h.quest("rune_mysteries");
    const manager = player.getSkillManager();
    const inventory = player.getInventory();
    const xpBefore = manager.getExperience(Skill.RUNECRAFTING);
    const runecraft = Skill.RUNECRAFTING.getIndex();
    assert.equal(quest.complete(player, { scroll: false }), true);

    const records = player.getAttribute(MANUAL_QUESTS);
    const record = records[quest.key];
    if (completion === "new completion") {
      assert.deepEqual(record.xp, [[runecraft, 500]]);
    } else {
      const xp = completion === "legacy save with captured XP" ? [[runecraft, 500], [null, 500]] : [[null, 500]];
      player.setAttribute(MANUAL_QUESTS, { ...records, [quest.key]: { ...record, xp } });
    }
    player.setAttribute(Prestige.ATTRIBUTE, { count: 1, relics: ["endless-harvest"] });
    inventory.resetItems();
    manager.setExperience(Skill.RUNECRAFTING, xpBefore);

    const duke = h.spawn(f, NpcIdentifiers.DUKE_HORACIO, DUKE_TILE);
    const claim = async () => {
      await h.talk(f, duke);
      await h.choose(f, "Claim rewards for Rune Mysteries");
    };
    player.setAttribute(SkillManager.XP_LOCKED_ATTRIBUTE, true);
    await claim();
    assert.ok(f.messages.some(({ text }) => text === "Enable experience gains for the reward skills before claiming."));
    assert.equal(inventory.getAmount(ItemIdentifiers.AIR_TALISMAN), 0);
    assert.equal(manager.getExperience(Skill.RUNECRAFTING), xpBefore);
    assert.equal(player.getAttribute(MANUAL_QUESTS)[quest.key].claimed, 0);

    player.setAttribute(SkillManager.XP_LOCKED_ATTRIBUTE, false);
    await claim();
    assert.ok(f.messages.some(({ text }) => text === "You claimed your Prestige 1 rewards for Rune Mysteries."));
    assert.equal(inventory.getAmount(ItemIdentifiers.AIR_TALISMAN), 1);
    assert.equal(manager.getExperience(Skill.RUNECRAFTING) - xpBefore, 500 * GameConstants.EXPERIENCE_MULTIPLIER * 6);
    assert.deepEqual(player.getAttribute(MANUAL_QUESTS)[quest.key].xp, [[runecraft, 500]]);
    await h.talk(f, duke);
    assert.notEqual(h.shown(f)?.title, "Prestige quest rewards");
  });
}

function setLevel(player, skill, level) {
  const manager = player.getSkillManager();
  manager.setMaxLevels(skill, level);
  manager.setCurrentLevel(skill, level, false);
}

function prestigeReset(t, original, at) {
  const { PlayerSave, Location, Inventory } = h.core;
  const save = PlayerSave.fromPlayer(original.player);
  const carry = acrossPrestige(original.player, save.attributes);
  save.resetProgress(new Location(...at), new Inventory(original.player).resetItems().getCopiedItems(), new Map(), {
    ...carry, "league:type": Prestige.TYPE, [Prestige.ATTRIBUTE]: { count: 1, relics: ["endless-harvest"] },
  });
  const f = actor(t, at);
  save.applyToPlayer(f.player);
  return f;
}

test("Fight Arena pays the visible transformed starter once after a prestige reset", async (t) => {
  const at = [2566, 3198, 0];
  h.core.RegionManager.loadMapFiles(at[0], at[1]);
  const original = actor(t, at);
  const quest = h.quest("fight_arena");
  quest.complete(original.player, { scroll: false });
  const f = prestigeReset(t, original, at);
  const lady = h.spawn(f, 12029, [2566, 3199, 0]);
  const { Skill, ItemIdentifiers, GameConstants } = h.core;
  const skills = f.player.getSkillManager();
  const before = skills.getExperience(Skill.ATTACK);
  await h.talk(f, lady);
  await h.choose(f, "Claim rewards for Fight Arena");
  assert.equal(f.player.getInventory().getAmount(ItemIdentifiers.COINS), 1000);
  assert.equal(skills.getExperience(Skill.ATTACK) - before, 12175 * GameConstants.EXPERIENCE_MULTIPLIER * 6);
  await h.talk(f, lady);
  assert.notEqual(h.shown(f)?.title, "Prestige quest rewards");
});

test("Tower of Life pays through the dungeon Homunculus and checks Construction", async (t) => {
  const at = [3038, 4394, 0];
  h.core.RegionManager.loadMapFiles(at[0], at[1]);
  const original = actor(t, at);
  h.quest("tower_of_life").complete(original.player, { scroll: false });
  const f = prestigeReset(t, original, at);
  const homunculus = h.spawn(f, h.core.NpcIdentifiers.HOMUNCULUS, [3038, 4395, 0]);
  const { Skill, GameConstants } = h.core;
  const skills = f.player.getSkillManager();
  const before = skills.getExperience(Skill.CONSTRUCTION);
  const claim = async () => {
    await h.talk(f, homunculus);
    await h.choose(f, "Claim rewards for Tower of Life");
  };
  await claim();
  const blocked = await h.converse(f, async () => {});
  assert.ok(blocked.some(line => line.includes("Construction level 10")), JSON.stringify(blocked));
  assert.equal(skills.getExperience(Skill.CONSTRUCTION), before);
  setLevel(f.player, Skill.CONSTRUCTION, 10);
  const eligibleBefore = skills.getExperience(Skill.CONSTRUCTION);
  await claim();
  assert.equal(skills.getExperience(Skill.CONSTRUCTION) - eligibleBefore, 1000 * GameConstants.EXPERIENCE_MULTIPLIER * 6);
  await h.talk(f, homunculus);
  assert.notEqual(h.shown(f)?.title, "Prestige quest rewards");
});

test("Daddy's Home opens a fresh prestige crate and preserves its opened state on reload", async (t) => {
  const at = [3240, 3471, 0];
  h.core.RegionManager.loadMapFiles(at[0], at[1]);
  const original = actor(t, at);
  const quest = h.quest("daddys_home");
  quest.complete(original.player, { scroll: false });
  quest.setStage(original.player, 14);
  const f = prestigeReset(t, original, at);
  const marlo = h.spawn(f, h.core.NpcIdentifiers.MARLO, [3240, 3472, 0]);
  const crate = h.core.CacheDefinitions.getObjId("daddyshome_reward");
  await h.talk(f, marlo);
  await h.choose(f, "Claim rewards for Daddy's Home");
  const inv = f.player.getInventory();
  assert.equal(inv.getAmount(crate), 1);
  assert.equal(quest.getStage(f.player), 13);
  await h.dispatch(f, { type: "inventory_action", widgetId: 149 << 16, slot: inv.getSlotForItemId(crate), itemId: crate, option: "Open" });
  assert.equal(quest.getStage(f.player), 14);
  assert.equal(inv.getAmount(h.core.ItemIdentifiers.MITHRIL_NAILS), 50);
  const saved = h.core.PlayerSave.fromPlayer(f.player);
  const reloaded = actor(t, at);
  saved.applyToPlayer(reloaded.player);
  h.PM.emitPlayerLogin({ player: reloaded.player, username: reloaded.player.getUsername(), isNewAccount: false });
  assert.equal(quest.getStage(reloaded.player), 14);
  const stock = reloaded.player.getInventory();
  stock.add(new h.core.Item(crate, 1), false);
  await h.dispatch(reloaded, { type: "inventory_action", widgetId: 149 << 16, slot: stock.getSlotForItemId(crate), itemId: crate, option: "Open" });
  assert.equal(stock.getAmount(h.core.ItemIdentifiers.MITHRIL_NAILS), 50);
});

test("Daddy's Home recovers a previously discarded prestige crate once", async (t) => {
  const at = [3240, 3471, 0];
  h.core.RegionManager.loadMapFiles(at[0], at[1]);
  const original = actor(t, at);
  const quest = h.quest("daddys_home");
  quest.complete(original.player, { scroll: false });
  quest.setStage(original.player, 14);
  const f = prestigeReset(t, original, at);
  const marlo = h.spawn(f, h.core.NpcIdentifiers.MARLO, [3240, 3472, 0]);
  const crate = h.core.CacheDefinitions.getObjId("daddyshome_reward");
  await h.talk(f, marlo);
  await h.choose(f, "Claim rewards for Daddy's Home");
  // Reproduce the old save after the unusable crate was consumed by Open.
  const inventory = f.player.getInventory();
  inventory.deleteAtSlot(inventory.getSlotForItemId(crate), 1);
  quest.setStage(f.player, 14);
  f.player.setAttribute("daddys-home:prestige-crate", 0);
  const save = h.core.PlayerSave.fromPlayer(f.player);
  const restored = actor(t, at);
  save.applyToPlayer(restored.player);
  h.PM.emitPlayerLogin({ player: restored.player, username: restored.player.getUsername(), isNewAccount: false });
  assert.equal(quest.getStage(restored.player), 13);
  const npc = h.spawn(restored, h.core.NpcIdentifiers.MARLO, [3240, 3472, 0]);
  await h.converse(restored, () => h.talk(restored, npc));
  const stock = restored.player.getInventory();
  assert.equal(stock.getAmount(crate), 1);
  await h.dispatch(restored, { type: "inventory_action", widgetId: 149 << 16, slot: stock.getSlotForItemId(crate), itemId: crate, option: "Open" });
  assert.equal(stock.getAmount(h.core.ItemIdentifiers.MITHRIL_NAILS), 50);
  h.PM.emitPlayerLogin({ player: restored.player, username: restored.player.getUsername(), isNewAccount: false });
  assert.equal(quest.getStage(restored.player), 14, "a second login cannot rearm the crate");
});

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
