"use strict";

const Common = require("./Common.LeagueMode");
const resetting = new WeakSet();
const retiredDrops = new WeakSet();

/** Replace the gameplay save, keeping the account's credentials, rank and identity. */
function reset({ player }) {
  const type = Common.leagueTypeOf(player);
  if (type === null) {
    player.sendMessage(Common.message("notLeague", { name: player.getDisplayName() }));
    return true;
  }
  if (resetting.has(player)) return true;
  const refusal = player.logoutRefusal();
  if (refusal) {
    player.sendMessage(refusal);
    return true;
  }
  const { PlayerSave, GameConstants, Inventory, ItemOnGroundManager } = Common.core;
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  const snapshot = PlayerSave.fromPlayer(player);
  snapshot.resetProgress(GameConstants.DEFAULT_LOCATION, new Inventory(player).resetItems().getCopiedItems(), new Map(), {
    [Common.LEAGUE_TYPE_ATTRIBUTE]: type,
    [Common.RESET_PENDING_ATTRIBUTE]: true,
  });
  resetting.add(player);
  // Autosaves and logout must keep writing the replacement, never the old live state.
  PlayerSave.saveAs(player, snapshot);
  try {
    persistence.checkSave(player);
    persistence.save(player, "league-developer-reset");
  } catch (error) {
    PlayerSave.saveAs(player, null);
    resetting.delete(player);
    Common.api.log(`League reset could not be saved for ${player.getUsername()}: ${error.message}`);
    player.sendMessage("Your league reset could not be saved. Your character has not been reset.");
    return true;
  }

  const drops = ItemOnGroundManager.ownedBy(player.getUsername().toLowerCase());
  for (const item of drops) retiredDrops.add(item);
  void persistence.flush(player).then(() => {
    for (const item of drops) if (!item.isPendingRemoval()) ItemOnGroundManager.deregister(item);
  }).catch(error => Common.api.log(`League reset save is still pending for ${player.getUsername()}: ${error.message}`));
  try {
    Common.api.emitCustomEvent("gravestones:forfeit", { player });
    player.sendMessage("Your league character has been completely reset, including prestige and permanent unlocks. Log back in to start fresh.");
  } finally {
    player.requestLogout();
  }
  return true;
}

function refuseRetiredDrop(request) {
  if (!retiredDrops.has(request.groundItem)) return;
  request.allow = false;
}

module.exports = function attach(api) {
  api.onCustomEvent("ground-items:take", refuseRetiredDrop);
};

module.exports.reset = reset;
