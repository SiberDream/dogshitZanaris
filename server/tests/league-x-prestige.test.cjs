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
const PotionStorage = require("../plugins/interface/banksettings/PotionStorage.BankSettings");
const Areas = require("../plugins/modes/leagueareas/Common.LeagueAreaUnlocks");
const AreaUnlock = require("../plugins/modes/leagueareas/Unlock.LeagueAreaUnlocks");
const Permanent = require("../plugins/modes/leagueareas/PermanentState.LeagueAreaUnlocks");
const Regions = require("../plugins/modes/leagueareas/Regions.LeagueAreaUnlocks");
const { ATTRIBUTE, GOALS } = require("../plugins/modes/league/PrestigeState.LeagueMode");
const { Player, PlayerSave, GameConstants, Item, ItemIdentifiers: Items, Location, Skill } = core;
const { validateSerializedSave } = require("../plugins/persistence/ValidateSave.SqlitePlayerPersistence");
const events = new Map(), npcTalk = new Map(), commands = new Map(), buttons = new Map();
const loginHandlers = [], commandRights = new Map();
const { echoBosses } = require("../plugins/modes/data/league-variants.json")[9];

const api = new Proxy({
  core,
  getPluginConfig: (_name, fallback) => fallback,
  getSkillManager: () => core.SkillManager,
  getWorld: () => core.World,
  getRegionManager: () => core.RegionManager,
  getItemOnGroundManager: () => core.ItemOnGroundManager,
  getTaskManager: () => ({ submit() {} }),
  log() {},
  persistAttribute: (key, value) => PlayerSave.persistAttribute(key, value),
  onCustomEvent: (name, handler) => events.set(name, [...(events.get(name) ?? []), handler]),
  emitCustomEvent: (name, payload) => {
    for (const handler of events.get(name) ?? []) handler(payload);
  },
  registerCommand: (name, handler, rights) => { commands.set(name, handler); commandRights.set(name, rights); },
  onPlayerLogin: handler => loginHandlers.push(handler),
  onNpcInteraction: (name, actions) => npcTalk.set(name, actions["Talk-to"]),
  onInterfaceActionButton: (id, handler) => buttons.set(id, handler),
  onCanGainExperience: (handler) => PluginManager.createApi("LeagueXPrestigeTest").onCanGainExperience(handler),
}, { get: (target, key) => target[key] ?? (() => {}) });

before(async () => {
  await CachePipeline.initialize(path.resolve(__dirname, ".."));
  League.init(api);
  Relics.init(api);
  require("../plugins/modes/league/Account.LeagueMode")(api);
  require("../plugins/modes/league/Commands.LeagueMode")(api);
  require("../plugins/modes/league/Reset.LeagueMode")(api);
  require("../plugins/modes/league/Tutorial.LeagueMode")(api);
  require("../plugins/modes/Points.LeagueMode").register(api);
  require("../plugins/modes/echobosses/Progress.EchoBosses").attach(api);
  Unlock(api);
  RelicInterface(api);
  require("../plugins/skills/runecrafting/Pouches.Runecrafting").attach(api);
  Sage(api);
  Prestige(api);
  Areas.init(api);
  AreaUnlock(api);
  require("../plugins/modes/leagueareas/Permanent.LeagueAreaUnlocks")(api);
  require("../plugins/modes/leaguetasks/Common.LeagueTasks").init(api);
  require("../plugins/modes/leaguetasks/Complete.LeagueTasks")(api);
  require("../plugins/modes/leaguetasks/Commands.LeagueTasks")(api);
  require("../plugins/modes/leaguerelics/Commands.LeagueRelics")(api);
  require("../plugins/modes/leagueareas/Commands.LeagueAreaUnlocks")(api);
  require("../plugins/interface/BankSettings.plugin").register(api);
  require("../plugins/npcs/Pets.plugin").register(api);
  require("../plugins/achievements/collectionlog/Data.CollectionLog")(api);
  require("../plugins/achievements/collectionlog/Progress.CollectionLog")(api);
  api.persistAttribute("toa:pet-morphs", []);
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

test("leagueunlock tops up real saved tasks to 300, retains every area and allows fresh area picks after areareset", () => {
  const { p, messages, varbits, varps } = player();
  const Tasks = require("../plugins/modes/leaguetasks/Common.LeagueTasks");
  const totalTasksVarbit = require("../plugins/modes/data/leagues.json").varbits.totalTasks;
  commands.get("leagueunlock")({ player: p });
  const tasks = p.getAttribute("league:tasks");
  assert.equal(Object.keys(tasks).length, 300);
  assert.equal(varbits.get(totalTasksVarbit), 300);
  assert.deepEqual(new Set(Areas.unlocked(p)), new Set(Areas.league(9).areas));
  assert.ok(Relics.points(p) >= Math.max(...Relics.catalog(Relics.leagueOf(p)).tiers.map(tier => tier.cost)));
  assert.ok(messages.at(-1).includes("300 completed tasks"));
  const ranges = Tasks.data.completionVarps.flatMap(([first, last]) => Array.from({ length: last - first + 1 }, (_, i) => first + i));
  const completionVarps = [...ranges, ...Tasks.extraCompletionVarps(9)];
  for (const [id, points] of Object.entries(tasks)) {
    const task = Tasks.task(9, id);
    if (!task) {
      assert.ok(id.startsWith("dev-unlock-all-"), "only the existing relic-point award is outside the catalog");
      continue;
    }
    assert.equal(points, task.points);
    assert.ok(varps.get(completionVarps[Math.floor(task.index / 32)]) & (1 << (task.index % 32)), id);
  }
  const saved = PlayerSave.fromPlayer(p);
  commands.get("leagueunlock")({ player: p });
  assert.deepEqual(p.getAttribute("league:tasks"), tasks, "repeat adds no tasks or points");
  const { p: restored } = player();
  saved.applyToPlayer(restored);
  assert.deepEqual(restored.getAttribute("league:tasks"), tasks, "task completions survive save/load");
  commands.get("areareset")({ player: restored });
  assert.deepEqual(Areas.runAreas(restored), [1, 2]);
  for (const id of [3, 4, 5]) {
    assert.equal(Areas.available(9, restored), true);
    assert.equal(AreaUnlock.unlock(restored, id), true);
  }
  assert.deepEqual(Areas.runAreas(restored), [1, 2, 3, 4, 5]);
  assert.equal(Areas.available(9, restored), false);
  assert.equal(commandRights.get("leagueunlock"), core.PlayerRights.DEVELOPER);
});

test("leagueunlock preserves a task total above 300 and refuses main characters", () => {
  const { p } = player();
  const Tasks = require("../plugins/modes/leaguetasks/Common.LeagueTasks");
  p.setAttribute("league:tasks", {
    ...Object.fromEntries(Tasks.catalog(9).tasks.slice(0, 310).map(task => [task.id, task.points])),
    "dev-unlock-all-fixture": 24000,
  });
  const original = { ...p.getAttribute("league:tasks") };
  commands.get("leagueunlock")({ player: p });
  assert.deepEqual(p.getAttribute("league:tasks"), original);
  const { p: main } = player("main", 9);
  commands.get("leagueunlock")({ player: main });
  assert.equal(main.getAttribute("league:tasks"), undefined);
  assert.equal(main.getAttribute(Areas.AREAS_ATTRIBUTE), undefined);
});

test("leaguereset replaces all gameplay progress, preserves credentials and rank, and starts the same league fresh", async t => {
  const { p } = player();
  p.setPasswordHashWithSalt("test-salt:hash");
  p.setRights(core.PlayerRights.DEVELOPER);
  p.setAttribute("login:tokens", [{ hash: "remembered", expires: Date.now() + 60000 }]);
  p.setAttribute(ATTRIBUTE, { count: 2, relics: ["power-miner", "endless-harvest"] });
  p.setAttribute(Permanent.ATTRIBUTE, { completed: [6], unlocked: [6] });
  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 3]);
  p.setAttribute(Relics.RELICS_ATTRIBUTE, { 0: 1, 1: 3 });
  p.setAttribute("prestige-test:vault", [{ id: Items.COINS, amount: 500 }]);
  goalPoints(p, 25000);
  p.getInventory().add(new Item(Items.COINS, 200000), false);
  p.getBank(4).add(new Item(Items.DRAGON_SCIMITAR, 3), false);
  p.getEquipment().setItem(core.Equipment.WEAPON_SLOT, new Item(Items.BRONZE_AXE, 1));
  p.getSkillManager().setMaxLevels(Skill.ATTACK, 99, false);
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  let stored, finishWrite;
  t.mock.method(persistence, "checkSave", character => {
    validateSerializedSave(JSON.stringify(PlayerSave.fromPlayer(character)), character.getUsername(), core.SkillManager.AMOUNT_OF_SKILLS);
  });
  const save = t.mock.method(persistence, "save", (character, reason) => {
    assert.equal(reason, "league-developer-reset");
    stored = PlayerSave.fromPlayer(character);
  });
  t.mock.method(persistence, "flush", () => new Promise(resolve => { finishWrite = resolve; }));
  const drop = { isPendingRemoval: () => false };
  t.mock.method(core.ItemOnGroundManager, "ownedBy", () => [drop]);
  const remove = t.mock.method(core.ItemOnGroundManager, "deregister", () => {});
  assert.equal(commandRights.get("leaguereset"), core.PlayerRights.DEVELOPER);
  commands.get("leaguereset")({ player: p });
  commands.get("leaguereset")({ player: p });
  assert.equal(save.mock.callCount(), 1);
  assert.equal(p.relogged, true);
  assert.deepEqual(Object.keys(stored.attributes).sort(), ["league:reset-pending", "league:type", "login:tokens"]);
  assert.equal(stored.getPasswordHashWithSalt(), "test-salt:hash");
  assert.equal(stored.getRights(), core.PlayerRights.DEVELOPER);
  assert.equal(stored.getInventory().filter(item => item.getId() >= 0).length, 0);
  assert.equal(stored.getBanks().size, 0);
  assert.equal(stored.getSkills().maxLevel[Skill.ATTACK.getIndex()], 1);
  const restored = player().p;
  stored.applyToPlayer(restored);
  assert.equal(restored.getEquipment().getValidItems().length, 0);
  assert.deepEqual(Relics.permanentKeys(restored), []);
  assert.deepEqual(Permanent.state(restored).unlocked, []);
  for (const login of loginHandlers) login({ player: restored, isNewAccount: false });
  assert.equal(League.leagueTypeOf(restored), 9);
  assert.equal(restored.getAttribute(League.RESET_PENDING_ATTRIBUTE), false);
  assert.equal(restored.getSkillManager().getMaxLevel(Skill.HERBLORE), 3);
  assert.equal(restored.getSkillManager().getMaxLevel(Skill.ATTACK), 1);
  assert.equal(restored.getBank(0).getAmount(Items.COINS), 25);
  assert.ok(restored.getInventory().contains(Items.BRONZE_AXE));
  const kit = restored.getInventory().getValidItems().map(item => [item.getId(), item.getAmount()]);
  for (const login of loginHandlers) login({ player: restored, isNewAccount: false });
  assert.deepEqual(restored.getInventory().getValidItems().map(item => [item.getId(), item.getAmount()]), kit);
  const take = { groundItem: drop, allow: true };
  api.emitCustomEvent("ground-items:take", take);
  assert.equal(take.allow, false);
  assert.equal(remove.mock.callCount(), 0);
  finishWrite();
  await Promise.resolve();
  assert.equal(remove.mock.callCount(), 1);
});

test("leaguereset leaves the live account intact when its save fails", t => {
  const { p, messages } = player();
  goalPoints(p, 5500);
  p.getInventory().add(new Item(Items.COINS, 123), false);
  t.mock.method(GameConstants.PLAYER_PERSISTENCE, "checkSave", () => { throw new Error("test writer failure"); });
  const remove = t.mock.method(core.ItemOnGroundManager, "deregister", () => {});
  commands.get("leaguereset")({ player: p });
  assert.equal(p.relogged, undefined);
  assert.equal(PlayerSave.fromPlayer(p).attributes[League.RESET_PENDING_ATTRIBUTE], undefined);
  assert.equal(PlayerSave.fromPlayer(p).getInventory().find(item => item.getId() === Items.COINS).getAmount(), 123);
  assert.equal(remove.mock.callCount(), 0);
  assert.match(messages.at(-1), /could not be saved/);
});

test("leaguereset refuses mains and characters that cannot log out", t => {
  const save = t.mock.method(GameConstants.PLAYER_PERSISTENCE, "save", () => {});
  const main = player("main", 9);
  commands.get("leaguereset")({ player: main.p });
  assert.equal(main.p.relogged, undefined);
  const busy = player();
  t.mock.method(busy.p, "logoutRefusal", () => "You cannot log out during combat.");
  commands.get("leaguereset")({ player: busy.p });
  assert.equal(busy.p.relogged, undefined);
  assert.equal(busy.messages.at(-1), "You cannot log out during combat.");
  assert.equal(save.mock.callCount(), 0);
});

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
  goalPoints(p, 5500);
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
  goalPoints(p, 25000);
  assert.equal(GOALS.length, 18);
  assert.deepEqual(GOALS.map(goal => goal.points),
    [5500, 9800, 9800, 12100, 14500, 16800, 16800, 21400, 21400, 25000, 25000, 25000, 25000, 25000, 25000, 25000, 25000, 25000]);
  for (const skill of Skill.values()) {
    if (skill === Skill.SAILING) continue;
    p.getSkillManager().setMaxLevels(skill, 99, false);
    p.getSkillManager().setCurrentLevels(skill, 1, false);
  }
  p.setAttribute("echo-boss:progress", { version: 1, kills: { cerberus: 10 }, best: {} });
  assert.deepEqual(Prestige.requirements(p, GOALS[16]).map(([, have]) => have), [25000, 2277, 1]);
  p.setAttribute("echo-boss:progress", {
    version: 1, kills: Object.fromEntries(Object.keys(echoBosses).map(boss => [boss, 1])), best: {},
  });
  assert.deepEqual(Prestige.requirements(p, GOALS[16]).map(([, have]) => have), [25000, 2277, 10]);
  assert.deepEqual(Prestige.requirements(p, GOALS[13]).map(([, have]) => have), [25000, 99, 23]);
});

test("the gateway's League X relic catalog has an icon for every selectable relic", () => {
  const { structRows, enumRows } = require("../plugins/modes/leaguerelics/Catalog.LeagueRelics");
  const ids = Relics.ids(4);
  const structs = new Map(structRows(4, 9).map(({ structId, params }) => [structId, params]));
  const tiers = enumRows(4, 9).filter(({ enumId }) => enumId !== ids.tiersEnum);
  assert.equal(tiers.length, 9);
  assert.equal(tiers.reduce((count, { entries }) => count + entries.length, 0), 27);
  const text = tier => structs.get(ids.passiveStruct(tier))[Relics.data.params.passiveText];
  assert.match(text(0), /Run energy/);
  assert.match(text(0), /clue scrolls/);
  assert.doesNotMatch(text(0), /2x as common/);
  assert.match(text(1), /2x as common/);
  assert.doesNotMatch(text(1), /Run energy|clue scrolls/);
  for (const [tier, { entries }] of tiers.entries()) {
    for (const [slot, structId] of entries) {
      assert.equal(structId, Relics.structIds(4, tier, slot, 9).relicStruct);
      const params = structs.get(structId);
      assert.ok(Number.isInteger(params[884] ?? params[881]), `${params[879]} needs a buff icon`);
    }
  }
});

test("Sage commits one safely reset League X save with the exact stack and new prestige", async t => {
  const { p } = player();
  goalPoints(p, 5500);
  p.getInventory().add(new Item(Items.COINS, 200000), false);
  p.getBank(0).add(new Item(Items.DRAGON_SCIMITAR, 2), false);
  p.getSkillManager().setMaxLevels(Skill.ATTACK, 80, false);
  const permanent = { completed: [1, 2], unlocked: [21] };
  p.setAttribute(Permanent.ATTRIBUTE, permanent);
  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 3]);
  p.setAttribute("prestige-test:vault", [{ id: Items.COINS, amount: 50 }]);
  p.setAttribute("bank-pin:hash", "preserved-test-pin");
  p.setAttribute("bank-settings:deposit-locks", 5);
  const potionStorage = {
    doses: { potionstore_agility_potion: 16 },
    sizes: { potionstore_vile_size_agility_potion: 3 },
    vials: 4,
    favourites: [0],
  };
  p.setAttribute(PotionStorage.STORAGE_ATTRIBUTE, potionStorage);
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
  assert.deepEqual(stored.attributes[ATTRIBUTE], { count: 1, relics: ["power-miner"] });
  assert.equal(stored.attributes["league:type"], 9);
  assert.equal(stored.attributes["league:tasks"], undefined);
  assert.equal(stored.attributes[Areas.AREAS_ATTRIBUTE], undefined);
  assert.deepEqual(stored.attributes[Permanent.ATTRIBUTE], permanent);
  assert.equal(stored.attributes["prestige-test:vault"], undefined);
  assert.equal(stored.attributes["bank-pin:hash"], "preserved-test-pin");
  assert.equal(stored.attributes["bank-settings:deposit-locks"], 5);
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
  assert.equal(stored.getSkills().maxLevel[Skill.HERBLORE.getIndex()], 3);
  assert.equal(stored.getSkills().level[Skill.HERBLORE.getIndex()], 3);
  assert.equal(stored.getSkills().experience[Skill.HERBLORE.getIndex()], core.SkillManager.getExperienceForLevel(3));
  assert.equal(core.SkillManager.calculateCombatLevel(stored.getSkills().maxLevel), 3);
  assert.deepEqual([stored.getPosition().getX(), stored.getPosition().getY()], [3222, 3218]);
  assert.equal(remove.mock.callCount(), 0, "old floor items stay until the write commits");
  const oldRun = { player: p, groundItem, allow: true };
  api.emitCustomEvent("ground-items:take", oldRun);
  assert.equal(oldRun.allow, true);
  const { p: returned, messages, varbits, varps } = player();
  stored.applyToPlayer(returned);
  assert.deepEqual(PotionStorage.storage(returned), { ...potionStorage, doses: {}, vials: 0 });
  assert.deepEqual(PotionStorage.storage(p), potionStorage, "building the reset save leaves the live store intact");
  const login = { player: returned, league: 4, leagueType: 9 };
  api.emitCustomEvent("league:login", login);
  assert.equal(returned.getSkillManager().getMaxLevel(Skill.HERBLORE), 3);
  assert.equal(returned.getSkillManager().getCurrentLevel(Skill.HERBLORE), 3);
  assert.deepEqual(returned.getAttribute("league:tasks"), { "complete-the-leagues-tutorial": 10 });
  api.emitCustomEvent("league:login", login);
  const points = require("../plugins/modes/data/leagues.json");
  assert.equal(varbits.get(points.varbits.totalTasks), 1);
  assert.equal(varps.get(points.varps.pointsCompleted), 10);
  assert.equal(messages.filter(message => message.includes("Complete the Leagues Tutorial")).length, 1);
  assert.deepEqual(Areas.unlocked(returned), [1, 2, 21]);
  assert.deepEqual(Areas.nextSlot(9, returned), { slot: 2, tasks: 60 });
  assert.equal(Permanent.choices(Permanent.state(returned)), 1);
  const newRun = { player: returned, groundItem, allow: true };
  api.emitCustomEvent("ground-items:take", newRun);
  assert.equal(newRun.allow, false, "a reconnect cannot take an old run's pile while the write settles");
  finishWrite();
  await write;
  assert.equal(remove.mock.callCount(), 1);
});

test("pets do not use prestige keep slots, but changes to them invalidate the preview", () => {
  const { p } = player();
  p.getInventory().add(new Item(Items.COINS, 20), false);
  p.getInventory().add(new Item(Items.OLMLET), false);
  p.getInventory().add(new Item(Items.BEAVER), false);
  const kept = Prestige.inventoryFor(p, 1);
  assert.deepEqual(kept.items.map(item => item.getId()), [Items.COINS]);
  p.getInventory().deleteNumber(Items.BEAVER, 1);
  assert.notEqual(Prestige.inventoryFor(p, 1).fingerprint, kept.fingerprint);
  p.getInventory().add(new Item(Items.BRONZE_AXE), false);
  assert.match(Prestige.inventoryFor(p, 1).error, /at most 1/);
});

test("prestige preserves pet records and log counts and banks physical pets without changing the old save", t => {
  const { p } = player();
  goalPoints(p, 5500);
  p.getInventory().add(new Item(Items.COINS, 200000), false);
  p.getInventory().add(new Item(Items.OLMLET).setMetaValue("test:pet", 7), false);
  p.getBank(0).add(new Item(Items.BEAVER, 2), false);
  p.getBank(1).add(new Item(Items.PHOENIX), false);
  p.getBank(1).add(new Item(Items.DRAGON_SCIMITAR), false);
  const petState = {
    "pets.owned": [Items.OLMLET, Items.BEAVER, Items.PHOENIX, Items.LIL_ZIK],
    "pets:active-item": Items.LIL_ZIK,
    "pets:last": Items.LIL_ZIK,
    "pets:variant": { [`item:${Items.LIL_ZIK}`]: core.NpcIdentifiers.LIL_MAIDEN },
    "pets:morph-unlocks": [`item:${Items.LIL_ZIK}`],
    "pets:beaver-unlocks": [1, 2],
    "pets:giant-squirrel-unlocks": [1],
    "pets:phoenix-unlocks": [1],
    "pets:rift-colours": [1, 2],
    "toa:pet-morphs": [14498, 14501, 14503],
  };
  for (const [key, value] of Object.entries(petState)) p.setAttribute(key, value);
  p.setAttribute("gauntlet:stats", { completions: { corrupted: 1 } });
  p.setAttribute("tzhaar-ket-rak:challenge-6", true);
  const logged = { [Items.OLMLET]: 3, [Items.BEAVER]: 2, [Items.LIL_ZIK]: 1, [Items.ABYSSAL_WHIP]: 4 };
  p.setAttribute("clog.items", logged);
  p.setAttribute("clog.counts", { 123: 40 });
  p.setAttribute("clog.recent", [[Items.BEAVER, 9000], [Items.ABYSSAL_WHIP, 9001]]);
  let stored;
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  t.mock.method(persistence, "checkSave", character => {
    validateSerializedSave(JSON.stringify(PlayerSave.fromPlayer(character)), character.getUsername(), core.SkillManager.AMOUNT_OF_SKILLS);
  });
  t.mock.method(persistence, "save", character => { stored = PlayerSave.fromPlayer(character); });
  t.mock.method(persistence, "flush", async () => {});
  t.mock.method(core.ItemOnGroundManager, "ownedBy", () => []);
  const dialogues = chooseThroughSage(p);
  dialogues.handleOption(2);
  assert.ok(stored);
  for (const [key, value] of Object.entries(petState)) assert.deepEqual(stored.attributes[key], value, key);
  const { PETS, checkMorphUnlock } = require("../plugins/npcs/Pets.plugin").__internals;
  const activityForms = PETS.filter(pet => ["CORRUPTED_YOUNGLLEF", "JALREK_JAD"].includes(pet.enumName));
  const { p: returned } = player();
  stored.applyToPlayer(returned);
  assert.equal(returned.getAttribute("gauntlet:stats"), undefined);
  assert.ok(returned.getAttribute("tzhaar-ket-rak:challenge-6") !== true);
  for (const pet of activityForms) assert.equal(checkMorphUnlock(returned, pet).ok, true, pet.enumName);
  assert.deepEqual(stored.getInventory().filter(item => item.getId() >= 0).map(item => item.getId()), [Items.COINS]);
  const bank = stored.getBanks().get(0);
  assert.equal(bank.find(item => item.getId() === Items.OLMLET).getMetaValue("test:pet"), 7);
  assert.equal(bank.find(item => item.getId() === Items.BEAVER).getAmount(), 2);
  assert.ok(bank.some(item => item.getId() === Items.PHOENIX));
  assert.ok(!bank.some(item => item.getId() === Items.DRAGON_SCIMITAR));
  assert.ok(!bank.some(item => item.getId() === Items.LIL_ZIK), "active follower is not duplicated into bank");
  assert.deepEqual(stored.attributes["clog.items"], { [Items.OLMLET]: 3, [Items.BEAVER]: 2, [Items.LIL_ZIK]: 1 });
  assert.deepEqual(stored.attributes["clog.recent"], [[Items.BEAVER, 9000]]);
  assert.equal(stored.attributes["clog.counts"], undefined);
  assert.deepEqual(p.getAttribute("clog.items"), logged);
  assert.equal(p.getInventory().getAmount(Items.OLMLET), 1);
  assert.equal(p.getBank(1).getAmount(Items.PHOENIX), 1);
});

test("login repairs legacy prestige Herblore levels once and saves the repaired skills", () => {
  for (const level of [1, 2]) {
    const { p } = player();
    p.setAttribute(ATTRIBUTE, { count: 1, relics: ["power-miner"] });
    p.getSkillManager().setLevel(Skill.HERBLORE, level);
    api.emitCustomEvent("league:login", { player: p, leagueType: 9 });
    const skills = p.getSkillManager();
    assert.equal(skills.getMaxLevel(Skill.HERBLORE), 3);
    assert.equal(skills.getCurrentLevel(Skill.HERBLORE), 3);
    assert.equal(skills.getExperience(Skill.HERBLORE), core.SkillManager.getExperienceForLevel(3));
    const saved = PlayerSave.fromPlayer(p);
    const { p: returned } = player();
    saved.applyToPlayer(returned);
    assert.equal(returned.getSkillManager().getMaxLevel(Skill.HERBLORE), 3);
    assert.equal(returned.getSkillManager().getExperience(Skill.HERBLORE), core.SkillManager.getExperienceForLevel(3));
    skills.setLevel(Skill.HERBLORE, 20);
    skills.setCurrentLevels(Skill.HERBLORE, 18, false);
    const before = JSON.stringify(PlayerSave.fromPlayer(p).getSkills());
    api.emitCustomEvent("league:login", { player: p, leagueType: 9 });
    assert.equal(JSON.stringify(PlayerSave.fromPlayer(p).getSkills()), before);
  }
});

test("legacy Herblore repair excludes unprestiged characters and other profiles and leagues", () => {
  for (const [profile, type, count] of [["league-x", 9, 0], ["main", 9, 1], ["league", 4, 1]]) {
    const { p } = player(profile, type);
    if (count) p.setAttribute(ATTRIBUTE, { count, relics: ["power-miner"] });
    const before = JSON.stringify(PlayerSave.fromPlayer(p).getSkills());
    api.emitCustomEvent("league:login", { player: p, leagueType: type });
    assert.equal(JSON.stringify(PlayerSave.fromPlayer(p).getSkills()), before);
  }
});

test("Sage rejects changed inventory, and a failed save leaves the original character intact", t => {
  const { p, messages } = player();
  goalPoints(p, 5500);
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
  assert.equal(original.attributes["league:tasks"]["test-fixture"], 5500);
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
  goalPoints(p, 5500);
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
  p.setAttribute(ATTRIBUTE, { count: 1, relics: ["power-miner"] });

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
  for (let rank = 0; rank < 10; rank++) prior.push(Prestige.options(p, { count: rank, relics: prior })[0].key);
  p.setAttribute(ATTRIBUTE, { count: 10, relics: prior });
  p.setAttribute(Relics.RELICS_ATTRIBUTE, {});
  assert.equal(RelicInterface.open({ player: p }), true);
  assert.deepEqual([varbits.get(selectionVarbits[0]), varbits.get(selectionOtherVarbits[0])], [1, 2]);
  assert.equal(Relics.chosen(p)[0], undefined);
  assert.equal(Unlock.unlock(p, 0, 3, { bankOpen: true }), true);
  assert.equal(Relics.hasRelic(p, "lumberjack"), true);
  assert.equal(varps.get(6399) & 7, 0b111);
});

test("18 prestiges unlock all 27 relics through permanent and final-run choices", () => {
  for (const order of [0, -1]) {
    const { p, messages } = player();
    const catalog = Relics.catalog(4, 9);
    const kept = [];
    for (let rank = 0; rank < GOALS.length; rank++) {
      const options = Prestige.options(p, { count: rank, relics: kept });
      assert.equal(options.length, rank < 9 ? 3 : 2);
      kept.push(options.at(order).key);
    }
    p.setAttribute(ATTRIBUTE, { count: GOALS.length, relics: kept });
    const available = catalog.tiers.flatMap(tier => tier.relics);
    assert.equal(available.length, 27);
    assert.equal(new Set(kept).size, 18);
    assert.equal(Relics.highestTier(p), -1);
    goalPoints(p, 25000);
    for (const [tier, row] of catalog.tiers.entries()) {
      const slot = row.relics.findIndex(relic => !Relics.hasRelic(p, relic.key));
      assert.ok(slot >= 0);
      assert.equal(Unlock.unlock(p, tier, slot + 1, { bankOpen: true }), true);
    }
    assert.equal(available.filter(relic => Relics.hasRelic(p, relic.key)).length, 27);
    assert.equal(Relics.prestigeExtra(p), null, "three choices per tier need no carried pick");
    assert.equal(League.xpMultiplier(p), 34);
    commands.get("rate")({ player: p });
    assert.match(messages.at(-1), /34x total XP/);
    p.getInventory().resetItems();
    for (const name of ["SAGES_AXE", "FLASK_OF_FERVOUR", "FORAGERS_POUCH", "TRANSMUTATION_LEDGER"]) {
      assert.ok(Collect.owed(p, 4).includes(Items[name]), name);
    }
  }
});

test("the Sage completes prestige 18 and persists the second permanent T9 relic", async t => {
  const { p } = player();
  const kept = [];
  for (let rank = 0; rank < 17; rank++) kept.push(Prestige.options(p, { count: rank, relics: kept })[0].key);
  p.setAttribute(ATTRIBUTE, { count: 17, relics: kept });
  goalPoints(p, 25000);
  for (const skill of Skill.values()) if (skill !== Skill.SAILING) {
    p.getSkillManager().setMaxLevels(skill, 99, false);
    p.getSkillManager().setCurrentLevels(skill, 99, false);
  }
  p.setAttribute("echo-boss:progress", { version: 1, kills: Object.fromEntries(Object.keys(echoBosses).map(key => [key, 1])), best: {} });
  p.getInventory().adds(Items.COINS, 200000);
  let stored;
  t.mock.method(GameConstants.PLAYER_PERSISTENCE, "checkSave", () => {});
  t.mock.method(GameConstants.PLAYER_PERSISTENCE, "save", character => { stored = PlayerSave.fromPlayer(character); });
  t.mock.method(GameConstants.PLAYER_PERSISTENCE, "flush", async () => {});
  const dialogues = chooseThroughSage(p);
  dialogues.handleOption(2);
  dialogues.handleOption(2);
  assert.equal(p.relogged, true);
  assert.equal(stored.attributes[ATTRIBUTE].count, 18);
  assert.equal(stored.attributes[ATTRIBUTE].relics.length, 18);
  assert.equal(stored.attributes[ATTRIBUTE].relics.at(-1), "flask-of-fervour");
  assert.equal(stored.attributes[require("../plugins/modes/league/PrestigeState.LeagueMode").CHOICE_VERSION_ATTRIBUTE], 2);
  await Promise.resolve();
});

test("nine-tier migration resets choices once, preserves earned prestige and leaves other progress intact", () => {
  const { CHOICE_VERSION_ATTRIBUTE, CHOICE_VERSION } = require("../plugins/modes/league/PrestigeState.LeagueMode");
  for (const count of [0, 1, 8, 15, 17, 18]) {
    const { p, messages } = player();
    const relics = Relics.data.leagues[4].tiers.flatMap(tier => tier.relics).slice(0, count).map(relic => relic.key);
    if (count) p.setAttribute(ATTRIBUTE, { count, relics });
    p.setAttribute(CHOICE_VERSION_ATTRIBUTE, 1);
    p.setAttribute(Relics.RELICS_ATTRIBUTE, { 0: 1, 4: 3, 7: 1 });
    p.setAttribute(Relics.PRESTIGE_EXTRA_ATTRIBUTE, "guardian");
    goalPoints(p, 25000);
    p.setAttribute(Permanent.ATTRIBUTE, { completed: [6], unlocked: [6] });
    p.getSkillManager().setLevel(Skill.ATTACK, 70);
    p.getInventory().adds(Items.COINS, 123);
    p.getInventory().adds(Relics.data.effects.infernalGathering.pickaxe, 1);
    p.getBank(2).adds(Relics.data.effects.infernalGathering.axe, 1);
    p.getEquipment().setItem(core.Equipment.WEAPON_SLOT, new Item(Relics.data.effects.infernalGathering.harpoon));
    Unlock.migrateChoices(p);
    assert.equal(p.getAttribute(CHOICE_VERSION_ATTRIBUTE), CHOICE_VERSION);
    assert.deepEqual(Relics.chosen(p), {});
    assert.deepEqual(Relics.permanentKeys(p), []);
    assert.equal(require("../plugins/modes/league/PrestigeState.LeagueMode").state(p, 9).count, count);
    assert.equal(League.xpMultiplier(p), 5 + count);
    assert.equal(Relics.points(p), 25000);
    assert.equal(p.getSkillManager().getMaxLevel(Skill.ATTACK), 70);
    assert.equal(p.getInventory().getAmount(Items.COINS), 123);
    assert.deepEqual(Permanent.state(p).unlocked, [6]);
    for (const id of Object.values(Relics.data.effects.infernalGathering).filter(Number.isInteger)) {
      if (id > 50000) assert.equal(core.Bank.owns(p, id), false);
    }
    assert.equal(p.getAttribute(Relics.PRESTIGE_EXTRA_ATTRIBUTE), null);
    assert.equal(p.relogged, undefined);
    assert.ok(messages.some(line => line.includes("new relic lineup")));
    assert.equal(Unlock.unlock(p, 0, 1), true);
    const restored = player().p;
    PlayerSave.fromPlayer(p).applyToPlayer(restored);
    Unlock.migrateChoices(restored);
    assert.deepEqual(Relics.chosen(restored), { 0: 1 }, "save/reload never resets the new choices again");
  }
  const other = player("league", 4).p;
  other.setAttribute(Relics.RELICS_ATTRIBUTE, { 4: 3 });
  Unlock.migrateChoices(other);
  assert.deepEqual(Relics.chosen(other), { 4: 3 });
});

test("the Sage restores all earned permanent choices across reconnects without prestige, XP or item resets", () => {
  const { CHOICE_VERSION_ATTRIBUTE, CHOICE_VERSION } = require("../plugins/modes/league/PrestigeState.LeagueMode");
  let { p } = player();
  p.setAttribute(CHOICE_VERSION_ATTRIBUTE, CHOICE_VERSION);
  p.setAttribute(ATTRIBUTE, { count: 15, relics: [] });
  p.getInventory().adds(Items.COINS, 500);
  p.getSkillManager().setLevel(Skill.ATTACK, 80);
  // A run pick made before reclaiming becomes permanent without wasting that run's choice.
  assert.equal(Unlock.unlock(p, 0, 1), true);
  const { npc: npcId, spawn } = Relics.data.leagues[4].sage;
  const npc = { getLocation: () => new Location(...spawn), isRegistered: () => true };
  const begin = () => {
    npcTalk.get("The Sage")({ player: p, npc, npcId });
    const manager = p.getDialogueManager();
    manager.handleOption(4);
    while (manager.getCurrent() instanceof core.StatementDialogue) manager.advance();
    const choices = manager.getCurrent().getOptions();
    assert.ok(choices.includes("Reclaim my permanent relic unlocks."));
    assert.ok(!choices.includes("Choose a relic and review my prestige."));
    manager.handleOption(3);
    return manager;
  };
  let manager = begin();
  manager.handleOption(1);
  const stale = manager.getCurrent();
  p.setLocation(new Location(3300, 3300, 0));
  manager.handleOption(1);
  assert.equal(Relics.permanentKeys(p).length, 0, "must still be at the Sage at confirmation");
  p.setLocation(new Location(...spawn));
  manager = begin();
  for (let i = 0; i < 15; i++) {
    if (i === 6) {
      const returned = player().p;
      PlayerSave.fromPlayer(p).applyToPlayer(returned);
      p = returned;
      Unlock.migrateChoices(p);
      manager = begin();
    }
    assert.match(manager.getCurrent().getTitle(), new RegExp(`relic ${i + 1}/15`));
    manager.handleOption(1);
    manager.handleOption(1);
    assert.equal(Relics.permanentKeys(p).length, i + 1);
  }
  stale.executeOption?.(1);
  assert.equal(Relics.permanentKeys(p).length, 15);
  assert.equal(p.getAttribute(ATTRIBUTE).count, 15);
  assert.equal(new Set(Relics.permanentKeys(p)).size, 15);
  assert.equal(Relics.chosen(p)[0], undefined);
  assert.equal(Unlock.unlock(p, 0, 3), true);
  assert.equal(p.getInventory().getAmount(Items.COINS), 500);
  assert.equal(p.getSkillManager().getMaxLevel(Skill.ATTACK), 80);
  assert.equal(Relics.points(p), 0);
  assert.equal(p.relogged, undefined);
  assert.ok(Collect.owed(p, 4).includes(Items.ECHO_AXE), "reclaimed relic items use the normal Sage collection flow");
});

test("a stock league character cannot access Prestige or inherit its XP bonus", () => {
  const { p, messages } = player("league", 4);
  p.setAttribute(ATTRIBUTE, { count: 1, relics: ["power-miner"] });
  const { npc: npcId, spawn } = Relics.data.leagues[4].sage;
  const npc = { getLocation: () => new Location(...spawn), isRegistered: () => true };
  npcTalk.get("The Sage")({ player: p, npcId, npc });
  assert.equal(p.getDialogueManager().getCurrent().getOptions().includes("League X prestige."), false);
  assert.equal(League.xpMultiplier(p), 5);
  assert.equal(Relics.hasRelic(p, "endless-harvest"), false);
  commands.get("rate")({ player: p });
  assert.match(messages.at(-1), /available in League X/);
});

test("League X checks regional capstones and excludes developer-assisted and incomplete runs", () => {
  const { p } = player();
  const emit = (type, payload) => api.emitCustomEvent(type, { player: p, ...payload });
  assert.deepEqual(Object.keys(Permanent.capstones).map(Number).sort((a, b) => a - b),
    Areas.league(9).areas.filter(id => id !== 1).sort((a, b) => a - b));

  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2]);
  for (const id of ["defeat-obor", "defeat-bryophyta", "equip-a-fire-cape"]) {
    emit("league:task-completed", { league: 9, id });
  }
  emit("inferno:run-won", { fullRun: false });
  assert.deepEqual(Permanent.state(p).completed, []);
  emit("inferno:run-won", { fullRun: true });

  for (const [region, task] of [[3, "Whispered"], [5, "Perfect Phosani's Nightmare"], [8, "Duke Sucellus Sleeper"]]) {
    p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2]);
    emit("combat-achievements:complete", { task });
    p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, region]);
    emit("combat-achievements:complete", { task, silent: true });
    assert.ok(!Permanent.state(p).completed.includes(region));
    emit("combat-achievements:complete", { task });
    assert.ok(Permanent.state(p).completed.includes(region));
  }

  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 6]);
  const toa = { solo: true, deaths: 0, raidLevel: 500, assisted: false };
  for (const bad of [{ solo: false }, { deaths: 1 }, { raidLevel: 499 }, { assisted: true }]) {
    emit("toa:completed", { ...toa, ...bad });
  }
  assert.ok(!Permanent.state(p).completed.includes(6));
  emit("toa:completed", toa);

  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 20]);
  const cox = { solo: true, challenge: true, deaths: 0, inTime: true, assisted: false };
  for (const bad of [{ solo: false }, { challenge: false }, { deaths: 1 }, { inTime: false }, { assisted: true }]) {
    emit("cox:completed", { ...cox, ...bad });
  }
  assert.ok(!Permanent.state(p).completed.includes(20));
  emit("cox:completed", cox);

  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 21]);
  emit("echo-boss:credited", { boss: "amoxliatl" });
  assert.ok(!Permanent.state(p).completed.includes(21));
  emit("echo-boss:credited", { boss: "sol-heredit" });
  emit("echo-boss:credited", { boss: "sol-heredit" });
  assert.deepEqual(Permanent.state(p).completed, [2, 3, 5, 8, 6, 20, 21]);
});

test("the three multi-clear capstones retain qualifying clears across failed attempts", () => {
  const { p } = player();
  const emit = (type, payload) => api.emitCustomEvent(type, { player: p, ...payload });
  const gauntlet = { mode: "corrupted", perfect: true };
  p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, 7]);
  p.setAttribute("league-x:area-capstone-streaks", { 7: 2 });
  emit("gauntlet:attempt-ended", gauntlet);
  emit("gauntlet:attempt-ended", { ...gauntlet, perfect: false });
  emit("gauntlet:attempt-ended", { ...gauntlet, echo: true });
  emit("gauntlet:attempt-ended", { ...gauntlet, mode: "normal" });
  emit("gauntlet:attempt-ended", gauntlet);
  assert.deepEqual(Permanent.state(p).completed, []);
  emit("gauntlet:attempt-ended", gauntlet);
  emit("gauntlet:attempt-ended", gauntlet);

  for (const [region, boss] of [[4, "thermonuclear-smoke-devil"], [11, "king-black-dragon"]]) {
    p.setAttribute(Areas.AREAS_ATTRIBUTE, [1, 2, region]);
    const clean = { boss, avoidableDamage: false };
    for (let i = 0; i < 4; i++) emit("echo-boss:credited", clean);
    emit("echo-boss:credited", { boss, avoidableDamage: true });
    emit("echo-boss:abandoned", { boss });
    emit("echo-boss:credited", { boss });
    for (let i = 0; i < 5; i++) emit("echo-boss:credited", clean);
    assert.ok(!Permanent.state(p).completed.includes(region));
    emit("echo-boss:credited", clean);
    emit("echo-boss:credited", clean);
  }
  assert.deepEqual(Permanent.state(p).completed, [7, 4, 11]);
});

test("the Sage spends permanent choices once without consuming a regular pick", () => {
  const { p, messages, varbits } = player();
  const { npc: npcId, spawn } = Relics.data.leagues[4].sage;
  const npc = { getLocation: () => new Location(...spawn), isRegistered: () => true };
  const dialogue = p.getDialogueManager();
  const regular = [1, 2, 6, 8, 21];
  p.setAttribute(Areas.AREAS_ATTRIBUTE, regular);
  api.emitCustomEvent("inferno:run-won", { player: p, fullRun: true });
  api.emitCustomEvent("echo-boss:credited", { player: p, boss: "sol-heredit" });
  assert.equal(Permanent.choices(Permanent.state(p)), 2);

  const openChoices = () => {
    assert.equal(npcTalk.get("The Sage")({ player: p, npc, npcId }), true);
    dialogue.handleOption(5);
    while (dialogue.getCurrent() instanceof core.StatementDialogue) dialogue.advance();
    dialogue.handleOption(3);
  };

  const destination = Areas.area(3);
  assert.equal(Regions.isOpen(9, p, destination.teleport.x, destination.teleport.y), false);
  openChoices();
  assert.ok(dialogue.getCurrent().getOptions().includes(destination.name));
  dialogue.handleOption(1);
  p.setLocation(new Location(3300, 3300, 0));
  dialogue.handleOption(1);
  assert.equal(Permanent.choices(Permanent.state(p)), 2, "confirmation requires the Sage");
  p.setLocation(new Location(...spawn));
  openChoices();
  dialogue.handleOption(1);
  dialogue.handleOption(1);
  dialogue.handleOption(1);
  assert.equal(Permanent.choices(Permanent.state(p)), 1);
  assert.deepEqual(Permanent.state(p).unlocked, [3]);
  assert.equal(Regions.isOpen(9, p, destination.teleport.x, destination.teleport.y), true);
  assert.deepEqual(Areas.runAreas(p), regular);
  assert.equal(varbits.get(Areas.data.varbits.selection[2]), 6);
  assert.match(messages.at(-1), /Asgarnia is permanently unlocked/);

  openChoices();
  const desertOption = dialogue.getCurrent().getOptions().indexOf(Areas.area(6).name) + 1;
  assert.ok(desertOption > 0);
  dialogue.handleOption(desertOption);
  dialogue.handleOption(1);
  assert.deepEqual(Permanent.state(p).unlocked, [3, 6]);
  assert.deepEqual(Areas.runAreas(p), regular);
  assert.equal(Permanent.choices(Permanent.state(p)), 0);
});

test("League X capstone entrances are inside the intended pick or starter areas", () => {
  const { p } = player();
  const entrances = [
    [2, "Inferno", [[2496, 5115]]],
    [3, "Whisperer", [[2922, 5827], [2656, 6393]]],
    [4, "Echo Thermy", [[2404, 9415], [2379, 9452], [2360, 9452]]],
    [5, "Phosani", [[3808, 9779]]],
    [6, "Tombs of Amascut", [[3357, 2713], [3359, 9128]]],
    [7, "Corrupted Gauntlet", [[3228, 6116], [3032, 6125]]],
    [8, "Duke Sucellus", [[2926, 10354], [3039, 6433]]],
    [11, "Echo KBD", [[3016, 3849], [3067, 10253]]],
    [20, "Chambers of Xeric", [[1234, 3567]]],
    [21, "Echo Sol", [[1795, 3106], [1799, 9506]]],
  ];
  const blocked = [];
  for (const [id, name, tiles] of entrances) {
    p.setAttribute(Areas.AREAS_ATTRIBUTE, [...Areas.league(9).defaults, id]);
    for (const [x, y] of tiles) {
      if (!Regions.isOpen(9, p, x, y)) blocked.push(`${name} entrance at ${x}, ${y} belongs to area ${Regions.areaAt(9, x, y)}`);
    }
  }
  assert.deepEqual(blocked, []);
  const hasGrantedQuest = (area, quest) => Areas.league(9).quests[area]?.some(name => name.startsWith(quest)) === true;
  assert.ok(hasGrantedQuest(7, "Song of the Elves"));
  assert.ok(hasGrantedQuest(6, "Desert Treasure II"));
  for (const area of [1, 2, 3, 8]) assert.equal(hasGrantedQuest(area, "Desert Treasure II"), false);
});
