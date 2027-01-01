/**
 * Developer commands. `::leaguetasks <search>` finds a league's tasks by name or id, with their
 * tier, points and whether the character has them, so `::leaguetask <id>` (LeagueMode) can
 * complete a real one.
 */
const Common = require("./Common.LeagueTasks");

const MAX_RESULTS = 10;

/** Developer preparation uses real catalog completions, including their client bits and points. */
function completeTasks(request) {
  const type = Common.leagueOf(request.player);
  if (type === null) return;
  const catalog = Common.catalog(type);
  if (!catalog || catalog.external) return;
  const completed = new Set(Common.completedIds(request.player));
  for (const task of catalog.tasks) {
    if (completed.size >= request.minimum) break;
    if (completed.has(task.id)) continue;
    const completion = { player: request.player, id: task.id, gift: true };
    Common.api.emitCustomEvent("league:complete-task", completion);
    if (completion.completed) completed.add(task.id);
  }
  request.done.push(`${Common.completedIds(request.player).length} completed tasks`);
}

function searchCommand({ player, parts }) {
  const search = parts.slice(1).join(" ").trim().toLowerCase();
  const type = Common.leagueOf(player);
  if (!search || type === null) {
    player.sendMessage(Common.message("searchUsage"));
    return true;
  }
  const completed = new Set(Common.completedIds(player));
  const matches = Common.catalog(type).tasks.filter((task) => task.id.includes(search.replace(/\s+/g, "-")) || task.name.toLowerCase().includes(search));
  if (!matches.length) {
    player.sendMessage(Common.message("searchNone", { league: Common.league(type)?.shortName ?? "Grid Master", search }));
    return true;
  }
  for (const task of matches.slice(0, MAX_RESULTS)) {
    player.sendMessage(Common.message("searchResult", {
      id: task.id, name: task.name, tier: Common.tierName(task.tier), points: task.points, done: completed.has(task.id) ? ", done" : "",
    }));
  }
  if (matches.length > MAX_RESULTS) player.sendMessage(Common.message("searchMore", { count: matches.length - MAX_RESULTS }));
  return true;
}

module.exports = function attach(api) {
  api.onCustomEvent("league:dev-complete-tasks", completeTasks);
  api.registerCommand("leaguetasks", searchCommand, api.core.PlayerRights.DEVELOPER, "Find league tasks by name or id: ::leaguetasks <search>");
};
