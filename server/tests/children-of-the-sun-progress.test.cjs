// Run after `yarn build`: node --test tests/children-of-the-sun-progress.test.cjs
//
// When Children of the Sun's varbits change, line by line, as the public recordings listed in
// docs/quests/children-of-the-sun/README.md show them. Real packets, plugins, cache and map.
const assert = require("node:assert/strict");
const { before, after, test } = require("node:test");
require("./helpers/clean-hook-log.cjs");
const h = require("./quest-capture-harness.cjs");

const SQUARE = [3224, 3426, 0], ROOF = [3203, 3474, 2];
const VARROCK_QUETZAL = [3277, 3412, 0], FORTIS_LANDING = [1700, 3141, 0];
const STAGE = 9632, MET_ALINA = 9646, GUARDS = [9633, 9634, 9635, 9636, 9637, 9640, 9641, 9642, 9643, 9644];
let core, N;

before(async () => {
  h.key = "children_of_the_sun";
  await h.setup([SQUARE, ROOF, VARROCK_QUETZAL, FORTIS_LANDING], { definitions: true });
  ({ core } = h);
  N = core.NpcIdentifiers;
});
after(() => h.teardown());

const own = (f) => [...core.World.getNpcs()].filter((npc) => npc && npc.isRegistered() && npc.getOwner?.() === f.player);

/** Logged in at `stage`, talking to its own `npcId`. */
async function talk(t, stage, at, npcId, attributes = {}) {
  const f = h.actor(t, { stage, at, done: [], attributes: { "children-of-the-sun:schema": 2, ...attributes } });
  h.PM.emitPlayerLogin({ player: f.player, username: f.player.getUsername() });
  await h.talk(f, own(f).find((npc) => npc.getId() === npcId));
  return f;
}

const bit = (f, id) => f.player.getPacketSender().getVarbit(id);

/** Reads on to `text`, with `check` on every line before it. */
async function readTo(f, text, check = () => {}) {
  for (let i = 0; i < 300; i++) {
    const line = h.shown(f);
    if (line?.text === text) return;
    check();
    if (line && line.text !== "") await h.continueLine(f); else h.tick(f);
  }
  assert.fail(`never said: ${text}`);
}

test("Alina has met the player from the line that asks them (fd0123f7 t104)", async (t) => {
  const f = await talk(t, 0, SQUARE, N.ALINA);
  await readTo(f, "Bah! Boring! What about you, stranger?", () => assert.equal(bit(f, MET_ALINA), 0));
  assert.equal(bit(f, MET_ALINA), 1);

  // One who left before it hears it all again; one who heard it does not.
  const left = await talk(t, 0, SQUARE, N.ALINA);
  await readTo(left, "Delegation?");
  left.player.getPacketSender().sendInterfaceRemoval();
  const alina = own(left).find((npc) => npc.getId() === N.ALINA);
  await h.talk(left, alina);
  assert.equal(h.shown(left).text, "So they're from the west?");
  await readTo(left, "Bah! Boring! What about you, stranger?");
  left.player.getPacketSender().sendInterfaceRemoval();
  await h.talk(left, alina);
  assert.match(h.shown(left).text, /^A whole land locked off/);
});

test("the marking starts with the player's last line to Tobyn (t507)", async (t) => {
  const f = await talk(t, 10, [3211, 3436, 0], N.SERGEANT_TOBYN);
  await readTo(f, "Alright, I'll get to it.", () => assert.equal(bit(f, STAGE), 10));
  assert.equal(bit(f, STAGE), 12);
  assert.deepEqual(GUARDS.map((id) => bit(f, id)), GUARDS.map(() => 1));
});

test("stage 18 comes with Itzla's \"Excellent!\" (t652), and one who stops there hears the talk again", async (t) => {
  const f = await talk(t, 16, ROOF, N.PRINCE_ITZLA_ARKAN);
  await readTo(f, "Excellent! Let's get started then.", () => assert.equal(bit(f, STAGE), 16));
  assert.equal(bit(f, STAGE), 18);
  f.player.getPacketSender().sendInterfaceRemoval();
  h.ticks(f, 4);
  await h.talk(f, own(f).find((npc) => npc.getId() === N.PRINCE_ITZLA_ARKAN));
  assert.equal(h.shown(f).text, "Ah, nilsal, sergeant.");
});

test("Itzla is gone, and the stage 22, three ticks into the fade as he departs (t826-829)", async (t) => {
  const f = await talk(t, 20, ROOF, N.SERGEANT_TOBYN);
  const itzla = () => own(f).some((npc) => npc.getId() === N.PRINCE_ITZLA_ARKAN);
  await readTo(f, "Now, they'll be missing me downstairs. Timoiva, and may the sun light your way!");
  await h.continueLine(f);
  const from = f.calls.find(({ name, args }) => name === "sendString" && args[0] === "Itzla departs.").tick;
  while (bit(f, STAGE) === 20 && f.tick < from + 10) {
    assert.equal(itzla(), true);
    h.tick(f);
  }
  assert.equal(f.tick - from, 3);
  assert.equal(bit(f, STAGE), 22);
  assert.equal(itzla(), false);
});

test("unlocking Varlamore in League X makes Primio immediately usable from Varrock", async (t) => {
  const f = h.actor(t, { at: VARROCK_QUETZAL, done: [] });
  const { player } = f;
  player.setProfile("league-x");
  player.setAttribute("league:type", 9);
  player.setAttribute("league:areas", [1, 2]);
  player.setAttribute("league:tasks", Object.fromEntries(Array.from({ length: 60 }, (_, i) => [`task-${i}`, 10])));
  // The headless harness has no content-data gateway for the league's unrelated world-map refresh.
  t.mock.method(player.getPacketSender(), "sendContentData", () => {});
  const primio = h.spawn(f, 13371, [3277, 3411, 0]);
  assert.equal(primio.getCurrentDefinition(player), undefined);

  assert.equal(require("../plugins/modes/leagueareas/Unlock.LeagueAreaUnlocks").unlock(player, 21), true);
  h.ticks(f, 15);
  assert.equal(h.quest().isComplete(player), true);
  assert.equal(h.quest("twilights_promise").isComplete(player), true);
  assert.equal(h.quest("perilous_moons").isComplete(player), true);
  assert.equal(bit(f, core.CacheDefinitions.getVarbitId("pmoon_eyatlalli_vis")), 1);
  assert.equal(bit(f, core.CacheDefinitions.getVarbitId("quetzal_fortis")), 2, "Renu's Fortis Travel option unlocks in the same tick");
  assert.deepEqual(primio.getCurrentDefinition(player)?.getActions().filter(Boolean), ["Travel"]);
  player.getPacketSender().sendInterfaceRemoval();
  await h.dispatch(f, { type: "npc_option", index: primio.getIndex(), clickType: 1 });
  h.ticks(f, 10);
  const here = player.getLocation();
  assert.deepEqual([here.getX(), here.getY(), here.getZ()], FORTIS_LANDING);
});

test("League X grants Perilous Moons on login if Varlamore was already unlocked", (t) => {
  const f = h.actor(t, { at: VARROCK_QUETZAL, done: ["children_of_the_sun", "twilights_promise"] });
  const { player } = f;
  player.setProfile("league-x");
  player.setAttribute("league:type", 9);
  player.setAttribute("league:areas", [1, 2, 21]);
  player.setAttribute("league:area-content", [1, 2, 21]);
  t.mock.method(player.getPacketSender(), "sendContentData", () => {});

  const quest = h.quest("perilous_moons");
  assert.equal(quest.isComplete(player), false);
  h.PM.emitCustomEvent("league:login", { player, league: 4, leagueType: 9 });
  h.ticks(f, 15);
  assert.equal(quest.isComplete(player), true);
  assert.equal(bit(f, core.CacheDefinitions.getVarbitId("pmoon_eyatlalli_vis")), 1);
});

test("login repairs completed saves that are missing the Varrock quetzal state", (t) => {
  const f = h.actor(t, { at: VARROCK_QUETZAL, done: [], stage: 24 });
  const { player } = f;
  const sender = player.getPacketSender();
  const travel = core.CacheDefinitions.getVarbitId("vmq2_first_travel");
  const visited = core.CacheDefinitions.getVarbitId("varlamore_visited");
  const login = () => h.PM.emitPlayerLogin({ player, username: player.getUsername() });
  login();
  assert.equal(bit(f, travel), 1, "a first-time visitor can talk to Regulus");
  sender.sendVarbit(visited, 1);
  f.connection.sendPlayerBootstrap();
  assert.equal(bit(f, travel), 4, "a previous visitor can use Travel");
  sender.sendVarbit(travel, 3);
  f.connection.sendPlayerBootstrap();
  assert.equal(bit(f, travel), 3, "an unfinished welcome keeps its progress");
});
