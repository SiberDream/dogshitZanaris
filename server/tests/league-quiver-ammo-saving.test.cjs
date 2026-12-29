// Demonic Pacts and League X: a worn Dizana's quiver saves ammo without an Ava's device.
const assert = require("node:assert/strict");
const path = require("node:path");
const { before, after, test } = require("node:test");
require("../dist/Server").Server.installProductionPathResolver();
const { CachePipeline } = require("../dist/game/cache/CachePipeline");
const { PluginManager: PM } = require("../dist/plugins/PluginManager");
const { Player } = require("../dist/game/entity/impl/player/Player");
const { PlayerSession } = require("../dist/net/PlayerSession");
const { GameConstants } = require("../dist/game/GameConstants");

let core, Quiver;
let next = 2400;

before(async () => {
  await CachePipeline.initialize(path.resolve(__dirname, ".."));
  GameConstants.setWorldProfile("league");
  PM.loadFromDirectory(path.resolve(__dirname, "../plugins"));
  core = PM.getCoreApi();
  core.RegionManager.init();
  PM.emitServerStartup({});
  Quiver = require("../plugins/items/DizanasQuiver.plugin");
});

function character(t, type) {
  const profile = type === 9 ? "league-x" : type === null ? "main" : "league";
  const channel = { kind: "test", remoteAddress: "127.0.0.1", isOpen: () => true, send: () => true, close() {}, onData() {}, onError() {}, onClose() {} };
  const player = new Player(new PlayerSession(channel));
  player.setIndex(next++);
  player.setUsername(`qvr${next}`);
  player.setProfile(profile);
  player.setAttribute("bot-skip-persistence", true);
  if (type !== null) player.setAttribute("league:type", type);
  player.setRegistered(true);
  player.setLocation(new core.Location(2475, 5144, 0));
  player.needsPlacement = false;
  PM.emitPlayerLogin({ player, username: player.getUsername(), isNewAccount: true, profile });
  for (let i = 0; i < 3; i++) core.TaskManager.process();
  player.setAttribute("league:tutorial-stage", 14);
  player.getInventory().resetItems();
  player.getPacketSender().sendInterfaceRemoval();
  t.after(() => {
    PM.emitPlayerLogout({ player, username: player.getUsername() });
    player.setRegistered(false);
    core.TaskManager.cancelTasks(player.getIndex());
  });
  return player;
}
after(() => PM.emitServerShutdown({}));

test("Demonic Pacts and League X recover ammunition with a worn quiver and no Ava upgrade", (t) => {
  const { DIZANAS_QUIVER, MAGIC_SHORTBOW, RUNE_ARROW } = core.ItemIdentifiers;
  let roll = 20;
  const getRandom = core.Misc.getRandom.bind(core.Misc);
  t.mock.method(core.Misc, "getRandom", (max) => max === 99 ? roll : getRandom(max));

  for (const [type, recovery] of [[6, 80], [9, 80], [5, 0], [4, 0], [null, 0]]) {
    const player = character(t, type);
    assert.equal(PM.rangedAmmoRecovery(player), 0, "the passive requires a worn quiver");
    player.getEquipment().setItem(core.Equipment.CAPE_SLOT, new core.Item(DIZANAS_QUIVER, 1));
    player.getEquipment().setItem(core.Equipment.WEAPON_SLOT, new core.Item(MAGIC_SHORTBOW, 1));
    player.setAttribute(Quiver.ATTRIBUTE, { id: RUNE_ARROW, amount: 5 });
    assert.equal(Number(player.getAttribute(Quiver.AVA_ATTRIBUTE)) || 0, 0);
    assert.equal(PM.rangedAmmoRecovery(player), recovery, `recovery in league ${type}`);

    roll = 20;
    assert.ok(PM.decrementRangedAmmo(player, null, 1), "uses the quiver's ammo stack");
    assert.equal(Quiver.stored(player).amount, recovery ? 5 : 4, "the first roll above the break chance is saved only in the opted-in leagues");
    roll = 19;
    assert.ok(PM.decrementRangedAmmo(player, null, 1));
    assert.equal(Quiver.stored(player).amount, recovery ? 4 : 3, "the ammo can still break");
  }
});
