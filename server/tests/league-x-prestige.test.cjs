const assert = require("node:assert/strict");
const path = require("node:path");
const { before, test } = require("node:test");
require("../dist/Server").Server.installProductionPathResolver();
const { CachePipeline } = require("../dist/game/cache/CachePipeline");
const { PluginManager } = require("../dist/plugins/PluginManager");
const core = PluginManager.getCoreApi();
const League = require("../plugins/modes/league/Common.LeagueMode");
const Relics = require("../plugins/modes/leaguerelics/Common.LeagueRelics");
const Unlock = require("../plugins/modes/leaguerelics/Unlock.LeagueRelics");
const Collect = require("../plugins/modes/leaguerelics/Collect.LeagueRelics");
const RelicInterface = require("../plugins/modes/leaguerelics/Interface.LeagueRelics");
const Sage = require("../plugins/modes/leaguerelics/Sage.LeagueRelics");
const Prestige = require("../plugins/modes/league/Prestige.LeagueMode");
const { ATTRIBUTE, GOALS } = require("../plugins/modes/league/PrestigeState.LeagueMode");
const { Player, PlayerSave, GameConstants, Item, ItemIdentifiers: Items, Location, Skill } = core;
const { validateSerializedSave } = require("../plugins/persistence/ValidateSave.SqlitePlayerPersistence");
const events = new Map(), npcTalk = new Map(), commands = new Map(), buttons = new Map();
const { echoBosses } = require("../plugins/modes/data/league-variants.json")[9];

const api = new Proxy({
  core,
  getPluginConfig: (_name, fallback) => fallback,
  getSkillManager: () => core.SkillManager,
  log() {},
  persistAttribute: (key, value) => PlayerSave.persistAttribute(key, value),
  onCustomEvent: (name, handler) => events.set(name, [...(events.get(name) ?? []), handler]),
  emitCustomEvent: (name, payload) => {
    for (const handler of events.get(name) ?? []) handler(payload);
  },
  registerCommand: (name, handler) => commands.set(name, handler),
  onNpcInteraction: (name, actions) => npcTalk.set(name, actions["Talk-to"]),
  onInterfaceActionButton: (id, handler) => buttons.set(id, handler),
  onCanGainExperience: (handler) => PluginManager.createApi("LeagueXPrestigeTest").onCanGainExperience(handler),
}, { get: (target, key) => target[key] ?? (() => {}) });

before(async () => {
  await CachePipeline.initialize(path.resolve(__dirname, ".."));
  League.init(api);
  Relics.init(api);
  require("../plugins/modes/league/Account.LeagueMode")(api);
  require("../plugins/modes/Points.LeagueMode").register(api);
  require("../plugins/modes/echobosses/Progress.EchoBosses").attach(api);
  Unlock(api);
  RelicInterface(api);
  require("../plugins/skills/runecrafting/Pouches.Runecrafting").attach(api);
  Sage(api);
  Prestige(api);
  api.persistAttribute("prestige-test:vault");
  api.persistAttribute("bank-pin:hash");
  api.persistAttribute("settings:values");
  api.persistAttribute("keybind_4668");
  api.persistAttribute("client-layout-root");
  api.persistAttribute("xp-drops:enabled");
});

function player(profile = "league-x", type = 9) {
  const p = new Player(null);
  p.setUsername("Prestige Test");
  p.setProfile(profile);
  p.setAttribute("league:type", type);
  p.setRegistered(true);
  p.setLocation(new Location(3223, 3215, 0));
  const messages = [];
  const varbits = new Map();
  const varps = new Map();
  const nativeSender = p.getPacketSender();
  const sender = new Proxy({}, { get: (_, key) => {
    const values = key === "sendVarbit" ? varbits : key === "sendConfig" ? varps : null;
    return values ? (id, value) => { values.set(id, value); return sender; } : () => sender;
  } });
  p.sendMessage = message => messages.push(message);
  p.getPacketSender = () => sender;
  p.requestLogout = () => { p.relogged = true; };
  return { p, messages, nativeSender, varbits, varps };
}

function goalPoints(p, points) {
  p.setAttribute("league:tasks", { "test-fixture": points });
}

function openRelicSelection(p) {
  // Sage's ID comes from the stock catalog data. A registered fixture at the real spawn is enough.
  const { npc: npcId, spawn } = Relics.data.leagues[4].sage;
  const npc = { getLocation: () => new Location(...spawn), isRegistered: () => true };
  assert.equal(npcTalk.get("The Sage")({ player: p, npc, npcId }), true);
  const dialogues = p.getDialogueManager();
  assert.ok(dialogues.getCurrent().getOptions().includes("League X prestige."));
  dialogues.handleOption(4);
  dialogues.advance();
  dialogues.advance();
  assert.ok(dialogues.getCurrent().getOptions().includes("Choose a relic and review my prestige."));
  dialogues.handleOption(3);
  return dialogues;
}

function chooseThroughSage(p) {
  const dialogues = openRelicSelection(p);
  dialogues.handleOption(1);
  assert.match(dialogues.getCurrent().getText(), /200,000 × Coins/i);
  dialogues.advance();
  dialogues.advance();
  assert.match(dialogues.getCurrent().getTitle(), /Reset your League X character/);
  return dialogues;
}

test("Sage closes the native relic selection before explaining an inventory refusal", t => {
  const { p, messages, nativeSender } = player();
  t.mock.method(p, "getPacketSender", () => nativeSender);
  t.mock.method(p, "getSession", () => ({ sendClientPacket() {} }));
  goalPoints(p, 4000);
  p.getInventory().add(new Item(Items.COINS, 1), false);
  p.getInventory().add(new Item(Items.BRONZE_AXE, 1), false);

  const dialogues = openRelicSelection(p);
  const group = core.OptionDialogue.OPTIONS_WIDGET_ID >>> 16;
  assert.equal(nativeSender.isChatboxInterface(group), true);
  t.mock.method(p, "sendMessage", message => {
    assert.equal(nativeSender.isChatboxInterface(group), false, "the refusal is visible in chat");
    messages.push(message);
  });

  dialogues.handleOption(1);

  assert.equal(dialogues.isActive(), false);
  assert.match(messages.at(-1), /Bring at most 1 occupied backpack slot\./);
  assert.equal(p.relogged, undefined);
});

test("the goal ladder uses base levels and ten current-run Echoes, excluding Sailing", () => {
  const { p } = player();
  goalPoints(p, 24000);
  assert.equal(GOALS.length, 15);
  assert.deepEqual(GOALS.map(goal => goal.points),
    [4000, 7500, 7500, 10000, 12500, 15000, 15000, 20000, 20000, 24000, 24000, 24000, 24000, 24000, 24000]);
  for (const skill of Skill.values()) {
    if (skill === Skill.SAILING) continue;
    p.getSkillManager().setMaxLevels(skill, 99, false);
    p.getSkillManager().setCurrentLevels(skill, 1, false);
  }
  p.setAttribute("echo-boss:progress", { version: 1, kills: { cerberus: 10 }, best: {} });
  assert.deepEqual(Prestige.requirements(p, GOALS[14]).map(([, have]) => have), [24000, 2277, 1]);
  p.setAttribute("echo-boss:progress", {
    version: 1, kills: Object.fromEntries(Object.keys(echoBosses).map(boss => [boss, 1])), best: {},
  });
  assert.deepEqual(Prestige.requirements(p, GOALS[14]).map(([, have]) => have), [24000, 2277, 10]);
  assert.deepEqual(Prestige.requirements(p, GOALS[13]).map(([, have]) => have), [24000, 99, 23]);
});

test("the gateway's League X relic catalog has an icon for every selectable relic", () => {
  const { structRows, enumRows } = require("../plugins/modes/leaguerelics/Catalog.LeagueRelics");
  const ids = Relics.ids(4);
  const structs = new Map(structRows(4, 9).map(({ structId, params }) => [structId, params]));
  const tiers = enumRows(4, 9).filter(({ enumId }) => enumId !== ids.tiersEnum);
  assert.equal(tiers.length, 8);
  assert.equal(tiers.reduce((count, { entries }) => count + entries.length, 0), 23);
  for (const [tier, { entries }] of tiers.entries()) {
    for (const [slot, structId] of entries) {
      assert.equal(structId, ids.relicStruct(tier, slot));
      const params = structs.get(structId);
      assert.ok(Number.isInteger(params[884] ?? params[881]), `${params[879]} needs a buff icon`);
    }
  }
});

test("Sage commits one safely reset League X save with the exact stack and new prestige", async t => {
  const { p } = player();
  goalPoints(p, 4000);
  p.getInventory().add(new Item(Items.COINS, 200000), false);
  p.getBank(0).add(new Item(Items.DRAGON_SCIMITAR, 2), false);
  p.getSkillManager().setMaxLevels(Skill.ATTACK, 80, false);
  p.setAttribute("prestige-test:vault", [{ id: Items.COINS, amount: 50 }]);
  p.setAttribute("bank-pin:hash", "preserved-test-pin");
  p.setAttribute("settings:values", { 7: 1 });
  p.setAttribute("keybind_4668", 2);
  p.setAttribute("client-layout-root", 164);
  p.setAttribute("xp-drops:enabled", true);
  let stored;
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  let finishWrite;
  const write = new Promise(resolve => { finishWrite = resolve; });
  t.mock.method(persistence, "flush", () => write);
  const groundItem = { isPendingRemoval: () => false };
  t.mock.method(core.ItemOnGroundManager, "ownedBy", () => [groundItem]);
  const remove = t.mock.method(core.ItemOnGroundManager, "deregister", () => {});
  t.mock.method(persistence, "checkSave", character => {
    validateSerializedSave(JSON.stringify(PlayerSave.fromPlayer(character)), character.getUsername(), core.SkillManager.AMOUNT_OF_SKILLS);
  });
  t.mock.method(persistence, "save", (character, reason) => {
    assert.equal(character.getProfile(), "league-x");
    assert.equal(reason, "league-x-prestige");
    assert.equal(stored, undefined);
    stored = PlayerSave.fromPlayer(character);
  });

  const dialogues = chooseThroughSage(p);
  dialogues.handleOption(2);
  dialogues.handleOption(2);
  assert.equal(p.relogged, true);
  assert.deepEqual(stored.attributes[ATTRIBUTE], { count: 1, relics: ["endless-harvest"] });
  assert.equal(stored.attributes["league:type"], 9);
  assert.equal(stored.attributes["league:tasks"], undefined);
  assert.equal(stored.attributes["prestige-test:vault"], undefined);
  assert.equal(stored.attributes["bank-pin:hash"], "preserved-test-pin");
  assert.deepEqual(stored.attributes["settings:values"], { 7: 1 });
  assert.equal(stored.attributes.keybind_4668, 2);
  assert.equal(stored.attributes["client-layout-root"], 164);
  assert.equal(stored.attributes["xp-drops:enabled"], true);
  assert.deepEqual(stored.getInventory().filter(item => item.getId() >= 0)
    .map(item => [item.getId(), item.getAmount()]), [[Items.COINS, 200000]]);
  const bank = stored.getBanks().get(0);
  assert.equal(bank.find(item => item.getId() === Items.COINS).getAmount(), 25);
  assert.ok(bank.some(item => item.getId() === Items.BRONZE_AXE));
  assert.equal(stored.getSkills().maxLevel[Skill.ATTACK.getIndex()], 1);
  assert.equal(stored.getSkills().maxLevel[Skill.HITPOINTS.getIndex()], 10);
  assert.equal(core.SkillManager.calculateCombatLevel(stored.getSkills().maxLevel), 3);
  assert.deepEqual([stored.getPosition().getX(), stored.getPosition().getY()], [3222, 3218]);
  assert.equal(remove.mock.callCount(), 0, "old floor items stay until the write commits");
  const oldRun = { player: p, groundItem, allow: true };
  api.emitCustomEvent("ground-items:take", oldRun);
  assert.equal(oldRun.allow, true);
  const { p: returned } = player();
  returned.setAttribute(ATTRIBUTE, stored.attributes[ATTRIBUTE]);
  const newRun = { player: returned, groundItem, allow: true };
  api.emitCustomEvent("ground-items:take", newRun);
  assert.equal(newRun.allow, false, "a reconnect cannot take an old run's pile while the write settles");
  finishWrite();
  await write;
  assert.equal(remove.mock.callCount(), 1);
});

test("Sage rejects changed inventory, and a failed save leaves the original character intact", t => {
  const { p, messages } = player();
  goalPoints(p, 4000);
  p.getInventory().add(new Item(Items.COINS, 200000), false);
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  const save = t.mock.method(persistence, "save", () => { throw new Error("test write failure"); });
  t.mock.method(persistence, "checkSave", () => {});
  let dialogues = chooseThroughSage(p);
  const coins = p.getInventory().getValidItems()[0];
  coins.setAmount(200001);
  dialogues.handleOption(2);
  assert.equal(save.mock.callCount(), 0);
  assert.match(messages.at(-1), /backpack changed/i);
  coins.setAmount(200000);

  dialogues = chooseThroughSage(p);
  dialogues.handleOption(2);
  assert.equal(save.mock.callCount(), 1);
  assert.equal(p.relogged, undefined);
  const original = PlayerSave.fromPlayer(p);
  assert.equal(original.attributes[ATTRIBUTE], undefined);
  assert.equal(original.attributes["league:tasks"]["test-fixture"], 4000);
  assert.match(messages.at(-1), /could not be saved/);
});

test("only backpack slots count and loaded containers must be emptied", () => {
  const { p } = player();
  p.getInventory().add(new Item(Items.COINS, 500000), false);
  assert.equal(Prestige.inventoryFor(p, 1).items[0].getAmount(), 500000);
  p.getEquipment().setItem(0, new Item(Items.BRONZE_SHORTSWORD, 1));
  assert.match(Prestige.inventoryFor(p, 1).error, /Unequip/);
  p.getEquipment().resetItems();
  p.getInventory().add(new Item(Items.LOOTING_BAG, 1), false);
  assert.match(Prestige.inventoryFor(p, 1).error, /at most 1/);
  api.onCustomEvent("storage:contents", query => {
    if (query.item.getId() === Items.LOOTING_BAG) query.contents.push({ id: Items.COINS, amount: 20 });
  });
  assert.match(Prestige.inventoryFor(p, 2).error, /Empty/i);
  p.getInventory().resetItems();
  p.getInventory().add(new Item(core.CacheDefinitions.getObjId("rcu_pouch_small"), 1), false);
  p.setAttribute("runecrafting:pouches", { small: { amount: 3, type: 2, decay: 0 } });
  assert.match(Prestige.inventoryFor(p, 1).error, /Empty your Small pouch/i);
});

test("noted stacks cannot be retained but ordinary stacks still can", () => {
  const { p, messages } = player();
  goalPoints(p, 4000);
  const noted = new Item(core.ItemDefinition.forId(Items.BRONZE_AXE).getNoteId(), 100);
  assert.equal(noted.getDefinition().isNoted(), true);
  p.getInventory().add(noted, false);
  assert.match(Prestige.inventoryFor(p, 1).error, /cannot keep noted items/i);
  openRelicSelection(p).handleOption(1);
  assert.match(messages.at(-1), /cannot keep noted items/i);
  assert.equal(p.relogged, undefined);

  p.getInventory().resetItems();
  p.getInventory().add(new Item(Items.COINS, 100), false);
  assert.equal(Prestige.inventoryFor(p, 1).items[0].getAmount(), 100);
});

test("the relic menu highlights permanent picks without spending a regular choice", () => {
  const { p, varbits, varps } = player();
  const { selectionVarbits, selectionOtherVarbits } = Relics.data;
  p.setAttribute(ATTRIBUTE, { count: 1, relics: ["endless-harvest"] });

  assert.equal(RelicInterface.open({ player: p }), true);
  assert.equal(varbits.get(selectionVarbits[0]), 0);
  assert.equal(varbits.get(selectionOtherVarbits[0]), 1);
  assert.equal(varps.get(6399), 0b001);
  assert.equal(Relics.chosen(p)[0], undefined);
  assert.equal(Unlock.unlock(p, 0, 2, { bankOpen: true }), true);
  assert.equal(varbits.get(selectionVarbits[0]), 2);
  assert.equal(varbits.get(selectionOtherVarbits[0]), 1);
  assert.equal(varps.get(6399), 0b011, "both tier-one relics are published to Display Relics");

  const prior = [];
  for (let rank = 0; rank < 9; rank++) prior.push(Prestige.options(p, { count: rank, relics: prior })[0].key);
  p.setAttribute(ATTRIBUTE, { count: 9, relics: prior });
  p.setAttribute(Relics.RELICS_ATTRIBUTE, {});
  assert.equal(RelicInterface.open({ player: p }), true);
  assert.deepEqual([varbits.get(selectionVarbits[0]), varbits.get(selectionOtherVarbits[0])], [1, 2]);
  assert.equal(Relics.chosen(p)[0], undefined);
  assert.equal(Unlock.unlock(p, 0, 3, { bankOpen: true }), true);
  assert.equal(Relics.hasRelic(p, "trickster"), true);
  assert.equal(varps.get(6399) & 7, 0b111);
});

test("the 15th reset leaves a final run path to all 23 relics", () => {
  const { p, messages } = player();
  const catalog = Relics.catalog(4, 9);
  const kept = [];
  for (let rank = 0; rank < 15; rank++) {
    const option = Prestige.options(p, { count: rank, relics: kept })[0];
    assert.ok(option, `No permanent relic available at Prestige ${rank + 1}`);
    kept.push(option.key);
  }
  p.setAttribute(ATTRIBUTE, { count: 15, relics: kept });
  const available = catalog.tiers.flatMap(tier => tier.relics).filter(relic => Relics.canPick(p, relic));
  assert.equal(available.length, 23);
  assert.equal(available.filter(relic => Relics.hasRelic(p, relic.key)).length, 15);
  assert.equal(League.xpMultiplier(p), 20);
  assert.equal(Relics.highestTier(p), -1, "permanent unlocks alone do not grant tier passives");
  goalPoints(p, 1200);
  assert.equal(Relics.highestTier(p), 2, "the fully owned tier still earns its passives");
  assert.equal(Unlock.unlock(p, 7, 3, { bankOpen: true }), false, "the carried choice requires tier 8");
  goalPoints(p, 24000);
  for (const [tier, row] of catalog.tiers.entries()) {
    const slot = row.relics.findIndex(relic => Relics.canPick(p, relic) && !Relics.hasRelic(p, relic.key));
    if (slot >= 0) assert.equal(Unlock.unlock(p, tier, slot + 1, { bankOpen: true }), true);
  }
  assert.equal(available.filter(relic => Relics.hasRelic(p, relic.key)).length, 22);
  const finalSlot = catalog.tiers[7].relics.findIndex(relic => !Relics.hasRelic(p, relic.key));
  const { group, clickzones, confirm } = Relics.data.interface;
  const nativeSlot = available.indexOf(catalog.tiers[7].relics[finalSlot]);
  assert.equal(RelicInterface.open({ player: p }), true);
  p.setInterfaceId(group);
  assert.equal(buttons.get(Unlock.uid(group, clickzones))({ player: p, slot: nativeSlot }), true);
  assert.equal(buttons.get(Unlock.uid(group, confirm))({ player: p }), true);
  assert.equal(Unlock.unlock(p, 7, finalSlot + 1, { bankOpen: true }), false);
  assert.equal(available.filter(relic => Relics.hasRelic(p, relic.key)).length, 23);
  assert.equal(Relics.prestigeExtra(p).slot, finalSlot + 1);
  assert.equal(League.xpMultiplier(p), 31);
  commands.get("rate")({ player: p });
  assert.match(messages.at(-1), /31x total XP/);
  p.getInventory().resetItems();
  assert.ok(Collect.owed(p, 4).includes(Items.SAGES_AXE), "the Sage can replace items from permanent relics");
});

test("a stock league character cannot access Prestige or inherit its XP bonus", () => {
  const { p, messages } = player("league", 4);
  p.setAttribute(ATTRIBUTE, { count: 1, relics: ["endless-harvest"] });
  const { npc: npcId, spawn } = Relics.data.leagues[4].sage;
  const npc = { getLocation: () => new Location(...spawn), isRegistered: () => true };
  npcTalk.get("The Sage")({ player: p, npcId, npc });
  assert.equal(p.getDialogueManager().getCurrent().getOptions().includes("League X prestige."), false);
  assert.equal(League.xpMultiplier(p), 5);
  assert.equal(Relics.hasRelic(p, "endless-harvest"), false);
  commands.get("rate")({ player: p });
  assert.match(messages.at(-1), /available in League X/);
});
