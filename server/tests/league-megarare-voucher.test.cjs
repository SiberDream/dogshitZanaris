// Run after `yarn build`: node --test tests/league-megarare-voucher.test.cjs
// Raid megarares in Raging Echoes, Demonic Pacts and League X. Real raid rollout and chest logging,
// followed by exchanging the voucher with the season's tutor (rsprox 227/01757 ticks 26310-26333).
process.env.DISABLE_PLAYER_BOTS = "1";
const assert = require("node:assert/strict");
const path = require("node:path");
const { before, after, test } = require("node:test");
require("../dist/Server").Server.installProductionPathResolver();
const { CachePipeline } = require("../dist/game/cache/CachePipeline");
const { NpcDefinitionLoader } = require("../dist/game/definition/loader/impl/NpcDefinitionLoader");
const { PluginManager: PM } = require("../dist/plugins/PluginManager");
const { Player } = require("../dist/game/entity/impl/player/Player");
const { PlayerSession } = require("../dist/net/PlayerSession");

let core, next = 1900;
before(async () => {
  await CachePipeline.initialize(path.resolve(__dirname, ".."));
  new NpcDefinitionLoader().load();
  PM.loadFromDirectory(path.resolve(__dirname, "../plugins"));
  core = PM.getCoreApi();
  PM.emitServerStartup({});
});
after(() => PM.emitServerShutdown({}));

function character(t, type) {
  const channel = { kind: "test", remoteAddress: "127.0.0.1", isOpen: () => true, send: () => true, close() {}, onData() {}, onError() {}, onClose() {} };
  const p = new Player(new PlayerSession(channel));
  p.setIndex(next++); p.setUsername("vch" + p.getIndex()); p.setRegistered(true);
  p.setAttribute("bot-skip-persistence", true);
  if (type !== null) { p.setProfile(type === 9 ? "league-x" : "league"); p.setAttribute("league:type", type); }
  p.setLocation(new core.Location(3222, 3218, 0)); p.needsPlacement = false;
  p.sendMessage = () => {};
  t.after(() => { p.setRegistered(false); core.TaskManager.cancelTasks(p); });
  return p;
}

const roll = (p, unique) => {
  const Rewards = require("../plugins/minigames/toa/Loot.TombsOfAmascut");
  Rewards.rollRaidLoot({
    players: [p], raidLevel: 300, totalDeaths: 1, lootPoints: () => 0,
    settings: { isActive: () => false }, forcedLoot: { player: p, unique },
  });
  return Rewards.sealedUnique(p);
};
const id = (gameval) => core.CacheDefinitions.getObjId(gameval);

const useOn = (p, npc) => {
  const npcId = core.CacheDefinitions.getNpcId(npc);
  const itemId = id("leagues_megarare_voucher");
  const slot = p.getInventory().getSlotForItemId(itemId);
  const target = new core.NPC(npcId, new core.Location(3223, 3214, 0));
  return PM.emitItemOnNpc({ player: p, target, definition: target.getDefinition(), npcId, itemId, slot,
    item: p.getInventory().getItems()[slot], handled: false });
};
const current = (p) => p.getDialogueManager().getCurrent();
const choose = (p, n) => p.getDialogueManager().handleResume(core.OptionDialogue.OPTIONS_WIDGET_ID, n);
const next_ = (p, times = 1) => { for (let i = 0; i < times; i++) p.getDialogueManager().advance(); };

test("only the voucher seasons convert a Tombs of Amascut megarare", (t) => {
  const shadow = id("tumekens_shadow_uncharged");
  assert.equal(roll(character(t, 5), shadow), id("leagues_megarare_voucher"));
  assert.equal(roll(character(t, 6), shadow), id("leagues_megarare_voucher"));
  assert.equal(roll(character(t, 9), shadow), id("leagues_megarare_voucher"));
  assert.equal(roll(character(t, 9), id("osmumtens_fang")), id("osmumtens_fang"));
  assert.equal(roll(character(t, 4), shadow), shadow);
  assert.equal(roll(character(t, null), shadow), shadow);
});

for (const [type, npc] of [[5, "league_sage"], [6, "league_6_tutor"], [9, "league_sage"]]) {
  test(`league ${type}: the voucher on the tutor is traded for the chosen weapon`, (t) => {
    const p = character(t, type);
    p.getInventory().adds(id("leagues_megarare_voucher"), 1);
    assert.equal(useOn(p, npc), true);
    assert.equal(current(p).getText(), type === 6 ? "You present the Leagues Tutor with a rare voucher" : "You present the Sage with a rare voucher");
    next_(p, 3); // present, rare, trade
    assert.deepEqual(current(p).getOptions(), ["Twisted Bow", "Scythe of Vitur", "Tumeken's Shadow"]);
    choose(p, 2);
    assert.equal(current(p).getText(), "You picked <col=ff3045>Scythe of Vitur (uncharged)</col>. Are you sure? This is not reversible.");
    next_(p);
    choose(p, 1); // changed my mind
    assert.equal(p.getInventory().getAmount(id("leagues_megarare_voucher")), 1);

    useOn(p, npc); next_(p, 3); choose(p, 1); next_(p); choose(p, 2);
    assert.match(current(p).getText(), /takes your voucher and hands you a Twisted bow\./);
    next_(p);
    assert.equal(p.getInventory().getAmount(id("twisted_bow")), 1);
    assert.equal(p.getInventory().getAmount(id("leagues_megarare_voucher")), 0);
  });
}

test("League X redeems each choice at the Sage, consuming one voucher without adding a log entry", (t) => {
  const voucher = id("leagues_megarare_voucher");
  const p = character(t, 9);
  const reloaded = character(t, 4);
  p.getInventory().adds(voucher, 3);
  reloaded.getInventory().adds(voucher, 1);
  assert.equal(useOn(reloaded, "league_sage"), false, "League IV uses the same NPC but has no voucher exchange");
  assert.equal(useOn(p, "league_6_tutor"), false, "League X uses its own tutor");

  const emit = PM.emitCustomEvent.bind(PM);
  const logged = [];
  t.mock.method(PM, "emitCustomEvent", (name, event) => {
    if (name === "collection-log:obtain" && event.player === p) logged.push(event.itemId);
    return emit(name, event);
  });
  for (const [index, weapon] of ["twisted_bow", "scythe_of_vitur_uncharged", "tumekens_shadow_uncharged"].entries()) {
    assert.equal(useOn(p, "league_sage"), true);
    next_(p, 3); choose(p, index + 1); next_(p); choose(p, 2); next_(p);
    assert.equal(p.getInventory().getAmount(id(weapon)), 1);
    assert.equal(p.getInventory().getAmount(voucher), 2 - index);
  }
  assert.deepEqual(logged, []);
});

// rsprox 227/01757 t26210, 227/910572 t6338: the log takes the weapon, not the voucher.
for (const [raid, weapon, rollAndOpen] of [
  ["Chambers of Xeric", "twisted_bow", (p, t) => {
    const Cox = require("../plugins/minigames/cox/Rewards.ChambersOfXeric");
    const name = p.getUsername();
    const raid = { players: [p], original: [name], challenge: false, points: new Map([[name, 8676]]), totalPoints: 8676, pointsOf: () => 8676 };
    const draws = [0, 0, 0.99]; // A purple, the solo raider, and the final unique (Twisted bow).
    t.mock.method(Math, "random", () => draws.shift() ?? 0.99);
    Cox.generate(raid, false);
    const reward = raid.rewards.get(name)[0].id;
    Cox.logRewards(p, raid);
    Cox.logRewards(p, raid);
    return reward;
  }],
  ["Theatre of Blood", "scythe_of_vitur_uncharged", (p) => {
    const Tob = require("../plugins/minigames/tob/Rewards.TheatreOfBlood");
    const raid = { players: [p], mode: "normal", size: 1, overallTicks: 1e9, member: () => ({ deaths: 0, rooms: { MAIDEN: { damage: 500 } } }) };
    const draws = [0, 0, 0.99]; // A purple, the solo raider, and the final unique (Scythe).
    const { loot, uniqueId } = Tob.rollRaid(raid, () => draws.shift() ?? 0.99);
    Tob.setLoot(p, loot.get(p));
    Tob.logLoot(p);
    Tob.logLoot(p);
    return uniqueId;
  }],
  ["Tombs of Amascut", "tumekens_shadow_uncharged", (p) => {
    const Toa = require("../plugins/minigames/toa/Loot.TombsOfAmascut");
    roll(p, id("tumekens_shadow_uncharged"));
    const reward = Toa.unsealUnique(p);
    Toa.logClaimed(p);
    Toa.logClaimed(p);
    return reward;
  }],
]) {
  test(`${raid}: League X rolls a voucher and opening its loot logs the raid's weapon once`, (t) => {
    const p = character(t, 9);
    const logged = [];
    const emit = PM.emitCustomEvent.bind(PM);
    t.mock.method(PM, "emitCustomEvent", (name, event) => {
      if (name === "collection-log:obtain" && event.player === p) logged.push(event.itemId);
      return emit(name, event);
    });
    assert.equal(rollAndOpen(p, t), id("leagues_megarare_voucher"));
    assert.equal(logged.filter(itemId => itemId === id(weapon)).length, 1);
    assert.ok(!logged.includes(id("leagues_megarare_voucher")));
  });
}
