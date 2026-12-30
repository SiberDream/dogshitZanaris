"use strict";

const Common = require("./Common.LeagueAreaUnlocks");
const Permanent = require("./PermanentState.LeagueAreaUnlocks");
const Unlock = require("./Unlock.LeagueAreaUnlocks");
const { canUseSage } = require("../league/Prestige.LeagueMode");
const { TYPE } = require("../league/PrestigeState.LeagueMode");

const capstones = Object.entries(Permanent.capstones).map(([id, capstone]) => ({ id: Number(id), ...capstone }));
const achievements = new Map(capstones.filter(entry => entry.achievement).map(entry => [entry.achievement, entry.id]));
const echoCapstones = new Map(capstones.filter(entry => entry.echo).map(entry => [entry.echo, entry]));

function pending(player, id) {
  if (Common.leagueOf(player) !== TYPE || !Common.unlocked(player).includes(id)) return null;
  const current = Permanent.state(player);
  return current && !current.completed.includes(id) ? current : null;
}

function earn(player, id) {
  const current = pending(player, id);
  if (!current) return;
  player.setAttribute(Permanent.ATTRIBUTE, { ...current, completed: [...current.completed, id] });
  player.sendMessage(`You completed the ${Common.area(id).name} capstone and earned a permanent area choice. Visit the Sage in Lumbridge.`);
  save(player);
}

function streak(player, id, clean) {
  if (!pending(player, id)) return;
  const saved = player.getAttribute(Permanent.STREAKS_ATTRIBUTE) ?? {};
  const previous = saved[id] ?? 0;
  const next = clean ? previous + 1 : 0;
  if (next === previous) return;
  player.setAttribute(Permanent.STREAKS_ATTRIBUTE, { ...saved, [id]: next });
  if (next >= Permanent.capstones[id].streak) earn(player, id);
  else save(player);
}

function achievement({ player, task, silent }) {
  const id = achievements.get(task);
  if (id !== undefined && !silent) earn(player, id);
}

function inferno({ player, fullRun }) {
  if (fullRun === true) earn(player, 2);
}

function tombs({ player, solo, deaths, raidLevel, assisted }) {
  if (solo === true && deaths === 0 && raidLevel >= 500 && assisted === false) earn(player, 6);
}

function gauntlet({ player, mode, echo, perfect }) {
  if (mode === "corrupted" && !echo) streak(player, 7, perfect === true);
}

function chambers({ player, solo, challenge, deaths, inTime, assisted }) {
  if (solo === true && challenge === true && deaths === 0 && inTime === true && assisted === false) earn(player, 20);
}

function echoCredited({ player, boss, avoidableDamage }) {
  const capstone = echoCapstones.get(boss);
  if (!capstone) return;
  if (capstone.streak) streak(player, capstone.id, avoidableDamage === false);
  else earn(player, capstone.id);
}

function echoAbandoned({ player, boss }) {
  const capstone = echoCapstones.get(boss);
  if (capstone?.streak) streak(player, capstone.id, false);
}

function save(player) {
  Common.api.emitCustomEvent("persistence:save", { player, reason: "league-x-permanent-areas" });
}

function candidates(record) {
  const { areas, defaults } = Common.league(TYPE);
  return areas.filter(id => !defaults.includes(id) && !record.unlocked.includes(id));
}

function redeem(player, npc, id) {
  if (!canUseSage(player, npc)) return;
  const current = Permanent.state(player);
  if (!current || Permanent.choices(current) < 1 || !candidates(current).includes(id)) {
    return open({ player, npc });
  }
  const alreadyOpen = Common.unlocked(player).includes(id);
  player.setAttribute(Permanent.ATTRIBUTE, { ...current, unlocked: [...current.unlocked, id] });
  player.getPacketSender().closeChatForPlayerAction();
  if (!alreadyOpen) Unlock.activatePermanent(player, TYPE, id);
  player.sendMessage(`${Common.area(id).name} is permanently unlocked and will stay open after prestige.`);
  save(player);
}

function menu(player, npc, title, options, action, chain = new Common.core.DialogueChainBuilder()) {
  const manager = player.getDialogueManager();
  const entry = new Common.core.OptionDialogue(chain.getDialogues().size, { executeOption: index => {
    if (manager.getCurrent() !== entry || !canUseSage(player, npc)) return;
    action(index - 1);
  } }, ...options).setTitle(title);
  manager.startDialogues(chain.add(entry));
}

function choose(player, npc, page = 0) {
  const record = Permanent.state(player);
  if (!record || Permanent.choices(record) < 1) return open({ player, npc });
  const available = candidates(record);
  if (!available.length) return open({ player, npc });
  const pageSize = 3;
  const pages = Math.ceil(available.length / pageSize);
  const start = (page % pages) * pageSize;
  const displayed = available.slice(start, start + pageSize);
  const options = displayed.map(id => Common.area(id).name);
  if (pages > 1) options.push("More areas.");
  options.push("Back.");
  menu(player, npc, "Choose a permanent area", options, index => {
    const id = displayed[index];
    if (id !== undefined) {
      menu(player, npc, `Permanently unlock ${Common.area(id).name}?`,
        ["Spend 1 permanent area choice.", "Back."], answer => {
          if (answer === 0) redeem(player, npc, id);
          if (answer === 1) choose(player, npc, page);
        });
    } else if (index === options.length - 1) {
      open({ player, npc });
    } else if (pages > 1 && index === displayed.length) {
      choose(player, npc, page + 1);
    }
  });
}

function showCapstones(player, npc, record) {
  const chain = new Common.core.DialogueChainBuilder();
  const accessible = Common.unlocked(player);
  const streaks = player.getAttribute(Permanent.STREAKS_ATTRIBUTE) ?? {};
  for (const { id, description, streak } of capstones) {
    const status = record.completed.includes(id) ? "Complete" : accessible.includes(id) ? "Available" : "Area locked";
    chain.add(new Common.core.StatementDialogue(chain.getDialogues().size,
      `${Common.area(id).name} (${status})<br>${description}` +
      (streak && status === "Available" ? `<br>Current streak: ${streaks[id] ?? 0} / ${streak}` : "")));
  }
  menu(player, npc, "Area capstones", ["Back."], () => open({ player, npc }), chain);
}

function open({ player, npc }) {
  if (!canUseSage(player, npc) || Common.leagueOf(player) !== TYPE) return;
  const record = Permanent.state(player);
  if (!record) return player.sendMessage("Your permanent area record could not be read. Ask the server owner.");

  const chain = new Common.core.DialogueChainBuilder();
  const balance = Permanent.choices(record);
  const available = candidates(record);
  chain.add(new Common.core.StatementDialogue(0, `Permanent area choices: ${balance}<br>` +
    (available.length ? "Complete each region's capstone once to earn a choice. Permanent areas stay open after prestige."
      : "All selectable areas are permanently unlocked.")));
  const names = record.unlocked.map(id => Common.area(id).name);
  for (let i = 0; i < names.length; i += 3) {
    chain.add(new Common.core.StatementDialogue(chain.getDialogues().size,
      `Permanent areas<br>${names.slice(i, i + 3).join("<br>")}`));
  }
  const options = ["Show area capstones.", "Close."];
  if (balance > 0 && available.length) options.push("Spend a permanent area choice.");
  menu(player, npc, "Permanent areas", options, index => {
    if (index === 0) showCapstones(player, npc, record);
    if (index === 2) choose(player, npc);
  }, chain);
}

module.exports = function attach(api) {
  api.persistAttribute(Permanent.ATTRIBUTE, null);
  api.persistAttribute(Permanent.STREAKS_ATTRIBUTE, {});
  api.onCustomEvent("combat-achievements:complete", achievement);
  api.onCustomEvent("inferno:run-won", inferno);
  api.onCustomEvent("toa:completed", tombs);
  api.onCustomEvent("gauntlet:attempt-ended", gauntlet);
  api.onCustomEvent("cox:completed", chambers);
  api.onCustomEvent("echo-boss:credited", echoCredited);
  api.onCustomEvent("echo-boss:abandoned", echoAbandoned);
  api.onCustomEvent("league-x:permanent-areas-open", open);
};
