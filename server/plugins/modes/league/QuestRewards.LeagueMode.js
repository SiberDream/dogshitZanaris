const Common = require("./Common.LeagueMode");
const Prestige = require("./PrestigeState.LeagueMode");
const Runtime = require("../../quests/QuestRuntime");
const { questMetadata } = require("../../quests/QuestList.QuestRuntime");
const { createEligibility } = require("../../quests/questhelper/Recommendations.QuestHelper");

const QUESTS_ATTRIBUTE = "league-x:manual-quests";
const RESTORE_ATTRIBUTE = "league-x:quest-restore-prestige";
const capture = new WeakMap();
const bypass = new WeakSet();
let starters;

const isLeagueX = (player) => Common.leagueTypeOf(player) === Prestige.TYPE;
const run = (player) => Prestige.state(player, Prestige.TYPE).count;
const records = (player) => player.getAttribute(QUESTS_ATTRIBUTE) ?? {};

function playerItems(player) {
  const inventory = player.getInventory().getValidItems();
  const bank = player.getBanks().flatMap(tab => tab?.getValidItems() ?? []);
  const ground = Common.core.ItemOnGroundManager.ownedBy(player.getUsername())
    .filter(item => !item.isPendingRemoval()).map(item => item.getItem());
  const totals = new Map();
  for (const item of [...inventory, ...bank, ...ground]) {
    const id = item.getId(), meta = item.getMeta();
    const key = JSON.stringify([id, meta]);
    const amount = (totals.get(key)?.amount ?? 0) + item.getAmount();
    totals.set(key, { id, meta, amount });
  }
  return totals;
}

function startReward({ player, quest, options }) {
  if (!isLeagueX(player) || options.experience === false || options.autoCompleted || options.source === "admin") return;
  capture.set(player, { quest, before: playerItems(player), xp: new Map() });
}

function recordXp({ player, skill, experience, preview }) {
  const recording = capture.get(player);
  if (!recording || preview) return;
  const id = skill.getIndex();
  recording.xp.set(id, (recording.xp.get(id) ?? 0) + experience);
}

function finishReward({ player, quest, granted }) {
  const recording = capture.get(player);
  if (recording?.quest !== quest) return;
  capture.delete(player);
  const { xp, before } = recording;
  const items = [];
  if (granted) {
    for (const [key, item] of playerItems(player)) {
      const amount = item.amount - (before.get(key)?.amount ?? 0);
      if (amount > 0) items.push({ ...item, amount });
    }
  }
  fillMissingQuestXp(quest, xp);
  for (const item of quest.prestigeRewardItems ?? []) {
    if (!items.some(earned => earned.id === item.id)) items.push(item);
  }
  player.setAttribute(QUESTS_ATTRIBUTE, {
    ...records(player),
    [quest.key]: { stage: quest.getStage(player), claimed: run(player), xp: [...xp], items },
  });
}

function fillMissingQuestXp(quest, xp) {
  const { Skill, CacheDefinitions } = Common.core;
  for (const { skillId, amount } of quest.xpRewards ?? []) {
    if (Skill.values().some(skill => skill.getIndex() === skillId) && amount > 0 && !xp.has(skillId)) {
      xp.set(skillId, amount);
    }
  }
  const cacheXp = questMetadata(quest, CacheDefinitions)?.stat_xp_awarded ?? [];
  for (let i = 0; i + 1 < cacheXp.length; i += 2) {
    const id = cacheXp[i], amount = cacheXp[i + 1];
    const skill = Skill.values().find(entry => entry.getClientId() === id);
    // Cache rewards are recorded in tenths. Some quests hand these over outside the completion scroll.
    if (skill && amount > 0 && !xp.has(skill.getIndex())) xp.set(skill.getIndex(), amount / 10);
  }
}

function savedRewardXp(quest, entries) {
  if (!entries.some(([id]) => id == null)) return entries;

  // Older completions could store a reward without a skill ID. JSON saves that ID as null.
  const xp = new Map(entries.filter(([id]) => id != null));
  fillMissingQuestXp(quest, xp);
  return [...xp];
}

/** Carry only the state of completed quests with recorded manual completion. */
function acrossPrestige(player, attributes) {
  const saved = records(player);
  const retained = {};
  const completed = {};
  let points = 0;
  for (const quest of Runtime.getRegisteredQuests()) {
    const record = saved[quest.key];
    if (!record || !quest.isComplete(player)) continue;
    completed[quest.key] = { ...record, stage: quest.getStage(player) };
    points += quest.questPoints ?? 0;
    const stage = Runtime.stageAttribute(quest.key);
    if (!quest.writeStage) retained[stage] = completed[quest.key].stage;
    for (const key of quest.prestigeKeepAttributes ?? []) {
      if (Object.hasOwn(attributes, key)) retained[key] = attributes[key];
    }
  }
  return { ...retained, [QUESTS_ATTRIBUTE]: completed, [Runtime.QUEST_POINTS_ATTRIBUTE]: points };
}

/** A quest with its own stage storage needs its writer after the reset save is loaded. */
function restore({ player }) {
  if (!isLeagueX(player)) return;
  const prestige = run(player);
  if (!prestige) return;
  const saved = records(player);
  for (const quest of Runtime.getRegisteredQuests()) {
    if (saved[quest.key]?.claimed === prestige) quest.restorePrestigeReward?.(player, prestige);
  }
  if (player.getAttribute(RESTORE_ATTRIBUTE) === prestige) return;
  for (const quest of Runtime.getRegisteredQuests()) {
    const record = saved[quest.key];
    if (record && !quest.isComplete(player)) quest.setStage(player, record.stage);
  }
  player.setAttribute(RESTORE_ATTRIBUTE, prestige);
}

function levelRequirements(player, quest) {
  const own = quest.prestigeStartRequirements?.(player);
  if (own) return own;
  const { CacheDefinitions, Skill } = Common.core;
  const eligibility = createEligibility({ cache: CacheDefinitions, Skill, getQuests: Runtime.getRegisteredQuests });
  return eligibility(player).get(quest.key)?.missing ?? ["Quest requirements unavailable"];
}

function atStarter(player, starter) {
  const { npc, location } = starter;
  const at = npc?.getLocation() ?? new Common.core.Location(location.x, location.y, location.z);
  const { PlayerStatus } = Common.core;
  return isLeagueX(player) && player.isRegistered() && !player.hasLeftWorld() &&
    player.getHitpoints() > 0 && !player.isLocked() && (!npc || npc.isRegistered()) &&
    player.getStatus() !== PlayerStatus.TRADING && player.getStatus() !== PlayerStatus.DUELING &&
    player.getLocation().getZ() === at.getZ() && player.getLocation().isWithinDistance(at, 3);
}

function pending(player, quest) {
  const record = records(player)[quest.key];
  return record && record.claimed < run(player) && quest.isComplete(player) &&
    (record.items.length || record.xp.length || quest.prestigeXpChoice) ? record : null;
}

function canClaim(player, starter, quest) {
  if (!atStarter(player, starter) || !pending(player, quest)) return false;
  const missing = [...levelRequirements(player, quest)];
  if (Runtime.questClosed(Common.api, player, quest.key)) missing.push("This quest cannot be started on this world");
  if (!missing.length) return true;
  const { DialogueChainBuilder, NpcDialogue, StatementDialogue } = Common.core;
  const dialogue = new DialogueChainBuilder();
  const npcId = starter.npc?.getContentId(player);
  const lines = [`To claim your rewards for ${quest.name}, you still need:`, ...missing];
  lines.forEach((line, index) => dialogue.add(npcId === undefined
    ? new StatementDialogue(index, line)
    : new NpcDialogue(index, npcId, line)));
  player.getDialogueManager().startDialogues(dialogue);
  return false;
}

function claim(player, starter, quest, extraXp = []) {
  if (!canClaim(player, starter, quest)) return;
  const record = pending(player, quest);
  const { Inventory, Item, Skill, SkillManager, GameConstants } = Common.core;
  const skills = player.getSkillManager();
  const xp = savedRewardXp(quest, record.xp);
  const awards = [...xp, ...extraXp].map(([id, amount]) => [Skill.values().find(skill => skill.getIndex() === id), amount]);
  if (awards.some(([skill, amount]) => !skill || (!skills.canGainExperience(skill, amount) &&
    skills.getExperience(skill) < SkillManager.MAX_EXPERIENCE))) {
    return player.sendMessage("Enable experience gains for the reward skills before claiming.");
  }
  const inventory = player.getInventory();
  const planned = new Inventory(player).setItems(inventory.getCopiedItems());
  for (const { id, amount, meta } of record.items) {
    const item = new Item(id, amount, meta);
    if (planned.getAddableAmount(item) < amount) return player.sendMessage("Make room in your inventory for the quest rewards.");
    planned.add(item, false);
  }
  const persistence = GameConstants.PLAYER_PERSISTENCE;
  persistence.checkSave(player);
  player.setAttribute(QUESTS_ATTRIBUTE, { ...records(player), [quest.key]: { ...record, xp, claimed: run(player) } });
  quest.onPrestigeReward?.(player, run(player));
  inventory.setItems(planned.getCopiedItems());
  inventory.refreshItems();
  for (const [skill, amount] of awards) skills.addExperience(skill, amount);
  persistence.save(player, "league-x-quest-rewards");
  player.sendMessage(`You claimed your Prestige ${run(player)} rewards for ${quest.name}.`);
}

function chooseReward(player, starter, quest, chosen = []) {
  const choice = quest.prestigeXpChoice;
  if (!choice || chosen.length === choice.count) return claim(player, starter, quest, chosen);
  if (!canClaim(player, starter, quest)) return;
  const pairs = choice.skills.flatMap(skill => [
    skill.getName(), () => chooseReward(player, starter, quest, [...chosen, [skill.getIndex(), choice.amount]]),
  ]);
  Common.api.sendMultiChatboxPrompt(player, `Choose a reward skill (${chosen.length + 1} of ${choice.count})`, ...pairs);
}

function indexStarters() {
  const npcs = new Map(), objects = new Map();
  const add = (index, ids, quest) => {
    for (const id of ids ?? []) {
      if (!index.has(id)) index.set(id, []);
      index.get(id).push(quest);
    }
  };
  for (const quest of Runtime.getRegisteredQuests()) {
    const row = questMetadata(quest, Common.core.CacheDefinitions);
    const seen = new Set();
    const visit = (id) => {
      if (id < 0 || seen.has(id)) return;
      seen.add(id);
      for (const variant of Common.core.CacheDefinitions.getNpc(id)?.transforms ?? []) visit(variant);
    };
    for (const id of [...(row?.startnpc ?? []), ...(quest.prestigeClaimNpcs ?? [])]) visit(id);
    add(npcs, seen, quest);
    add(objects, row?.startloc, quest);
  }
  starters = { npcs, objects };
}

function starterQuests({ npc, npcId, objectId }) {
  if (!starters) indexStarters();
  if (!npc) return starters.objects.get(objectId) ?? [];
  const ids = new Set([npcId, npc.getId()]);
  return [...new Set([...ids].flatMap(id => starters.npcs.get(id) ?? []))];
}

function starterMenu(event) {
  const { player, npc, definition, clickType } = event;
  if (!isLeagueX(player) || !run(player) || bypass.has(player)) return;
  if (npc ? definition?.getActions()?.[clickType - 1]?.toLowerCase() !== "talk-to" : clickType !== 1) return;
  const eligible = starterQuests(event).filter(quest => pending(player, quest));
  if (!eligible.length) return;
  const normalInteraction = () => {
    if (!atStarter(player, event)) return;
    bypass.add(player);
    try {
      if (npc) Common.api.emitNpcInteraction({ ...event, handled: false });
      else Common.api.emitObjectInteraction({ ...event, handled: false });
    }
    finally { bypass.delete(player); }
  };
  const showPage = (offset = 0) => {
    if (!atStarter(player, event)) return false;
    const end = Math.min(offset + 3, eligible.length);
    const pairs = eligible.slice(offset, end).flatMap(quest => [
      `Claim rewards for ${quest.name}`, () => chooseReward(player, event, quest),
    ]);
    if (end < eligible.length) pairs.push("More quests", () => showPage(end));
    else if (offset) pairs.push("First page", () => showPage());
    pairs.push(npc ? "Talk normally" : "Use normally", normalInteraction);
    return Common.api.sendMultiChatboxPrompt(player, "Prestige quest rewards", ...pairs);
  };
  event.handled = showPage() === true;
}

module.exports = function attach(api) {
  api.persistAttribute(QUESTS_ATTRIBUTE, {});
  api.persistAttribute(RESTORE_ATTRIBUTE, 0);
  api.onCustomEvent("quest:reward-started", startReward);
  api.onCustomEvent("quest:reward-finished", finishReward);
  api.onCanGainExperience(recordXp);
  api.onBeforeNpcInteraction(starterMenu);
  api.onBeforeObjectInteraction(starterMenu);
  api.onPlayerLogin(restore);
  api.onServerStartup(indexStarters);
};

module.exports.acrossPrestige = acrossPrestige;
module.exports.hasUntrackedCompletions = (player) => {
  const saved = records(player);
  return Runtime.getRegisteredQuests().some(quest =>
    quest.isComplete(player) && !quest.experienceWithheld(player) && !saved[quest.key]);
};
