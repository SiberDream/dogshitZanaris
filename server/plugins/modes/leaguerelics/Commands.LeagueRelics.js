/**
 * League relic developer commands. Use `::leaguerelic` to avoid the official client's Relic unlock
 * emote shortcut; `::relic` remains available for clients that forward it as a server command.
 * `::leagueunlock` (`league:dev-unlock-all`): the League Points every tier costs, through the real award path, so
 * each tier can be chosen in the interface (one relic a tier, as live).
 */
const Common = require("./Common.LeagueRelics");
const Unlock = require("./Unlock.LeagueRelics");

function relicCommand({ player, parts }) {
  const type = Common.leagueOf(player);
  if (type === null) {
    player.sendMessage(Common.message("notLeague"));
    return true;
  }
  if (String(parts[1] ?? "").toLowerCase() === "reset") {
    const target = parts[2]?.toLowerCase();
    if ((target === "all" || (target === undefined && parts[0].toLowerCase() === "relic")) && parts.length <= 3) {
      Unlock.reset(player);
      player.sendMessage("Your relics have been reset; every tier can be chosen again.");
      return true;
    }
    const tier = Number(target);
    if (parts.length !== 3 || !Number.isInteger(tier) || tier < 1 || tier > Common.catalog(type, Common.seasonOf(player)).tiers.length) {
      player.sendMessage(Common.message("relicUsage"));
      return true;
    }
    const reset = Unlock.reset(player, tier - 1);
    player.sendMessage(reset ? `Choose a new Tier ${tier} relic in the Leagues menu.` : `You have no Tier ${tier} relic to reset.`);
    return true;
  }
  if (parts.length < 3) {
    const picks = Common.chosen(player);
    const season = Common.seasonOf(player);
    const names = Object.entries(picks).map(([tier, slot]) => `T${Number(tier) + 1} ${Common.relic(type, Number(tier), slot, season)?.name ?? "?"}`);
    const extra = Common.reloadedPick(player);
    if (extra) names.push(`(Reloaded) ${extra.name}`);
    player.sendMessage(Common.message("relicList", {
      league: Common.league(type).shortName, relics: names.length ? names.join(", ") : Common.message("relicNone"),
    }));
    return true;
  }
  const tier = Number(parts[1]);
  const slot = Number(parts[2]);
  if (!Number.isInteger(tier) || tier < 1 || tier > Common.catalog(type, Common.seasonOf(player)).tiers.length || !Number.isInteger(slot) || slot < 1 || slot > 3) {
    player.sendMessage(Common.message("relicUsage"));
    return true;
  }
  Unlock.unlock(player, tier - 1, slot);
  return true;
}

function unlockAllTiers(request) {
  const { player } = request;
  const type = Common.leagueOf(player);
  const tiers = type === null ? [] : Common.catalog(type, Common.seasonOf(player))?.tiers ?? [];
  if (!tiers.length) return;
  const needed = Math.max(...tiers.map((tier) => tier.cost | 0)) - Common.points(player);
  if (needed > 0) {
    const award = { player, id: `dev-unlock-all-${Date.now()}`, points: needed, name: "Developer unlock", awarded: false };
    Common.api.emitCustomEvent("league:award-task", award);
    if (!award.awarded) return;
  }
  request.done.push(`every relic tier (${Common.points(player)} League Points)`);
}

function resetRelics({ player }) {
  if (Common.leagueOf(player) === null) {
    player.sendMessage(Common.message("notLeague"));
    return true;
  }
  player.getPacketSender().sendInterfaceRemoval();
  Unlock.reset(player, undefined, { removeItems: true });
  player.sendMessage("Your current-run relic choices have been reset and their relic items removed. Permanent relic unlocks and their items are kept.");
  return true;
}

module.exports = function attach(api) {
  api.onCustomEvent("league:dev-unlock-all", unlockAllTiers);
  api.registerCommand("leaguerelic", relicCommand, api.core.PlayerRights.DEVELOPER, "List, choose, or reset league relics: ::leaguerelic [tier] [slot] | ::leaguerelic reset <tier|all>");
  api.registerCommand("relic", relicCommand, api.core.PlayerRights.DEVELOPER, "Alias for ::leaguerelic.");
  api.registerCommand("relicreset", resetRelics, api.core.PlayerRights.DEVELOPER, "Reset all your league relic choices and remove relic items.");
};
