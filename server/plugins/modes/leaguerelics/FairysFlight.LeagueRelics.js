/**
 * Fairy's Flight (https://oldschool.runescape.wiki/w/Fairy's_Flight_(Raging_Echoes_League)),
 * Trailblazer Reloaded's tier 2 and Raging Echoes' tier 3 relic, and Demonic Pacts' Nature's Accord
 * (alias `nature-s-accord`): the fairy mushroom teleports to any fairy ring, spirit tree (those the
 * character could travel to by tree) or tool leprechaun, in unlocked areas, from the Wilderness too
 * except to a spirit tree (Wiki, Fairy mushroom). The cache's options: Teleport and Last-destination
 * carried; Fairy-Ring, Spirit-tree, Tool-leprechauns and Last-destination worn.
 *
 * As live (rsprox 234/3275): Teleport asks in the chat ("Fairy mushroom teleports": "Fairy rings.",
 * "Spirit trees.", "Tool Leprechauns."), and each opens the real thing:
 * - Fairy rings: the fairy ring dials and travel log (FairyRings), with no staff or quest asked; its
 *   Confirm teleports as a ring does, within the relic's areas and from any Wilderness level.
 * - Spirit trees: the spirit trees' own menu (SpiritTrees, greyed as a tree greys them); a pick
 *   teleports as the mushroom does: human_fairy_vanish and the flower ring with synth 1098, the move
 *   3 ticks later.
 * - Tool Leprechauns: no recording; they are listed in the menu interface (187), as the trees are.
 * Last-destination repeats the last, with the mushroom's cast. Unlocking it completes Tree Gnome Village
 * (Wiki: "Unlocking this relic will autocomplete the Tree Gnome Village quest").
 */
const Common = require("./Common.LeagueRelics");
const Teleports = require("./Teleports.LeagueRelics");
const Window = require("./TeleportWindow.LeagueRelics");

const KEY = "fairy-mushroom";
const ITEM_KEYS = ["FAIRY_MUSHROOM", "FAIRY_MUSHROOM_2"];
/** Spirit trees keep their own Wilderness rule (Wiki: "except spirit tree locations"). */
const SPIRIT_TREE_WILDERNESS_LEVEL = 20;

let effect;
let leprechauns = null;
let cast = null;

function active(player) {
  return Common.effectActive(player, effect);
}

/** The mushroom's own teleport, as recorded (data `cast`). */
function mushroomCast() {
  cast ??= Teleports.itemCast(effect.cast);
  return cast;
}

/**
 * A ring's destination remembered for Last-destination, as go remembers its own: `exact`, so it lands
 * on the ring's centre as the ring did, not on the nearest tile the movement queue counts open (the
 * ring's centre is solid to it, and the first open tile found is the south-west one).
 */
function remember(player, label, location, wildernessLevel) {
  player.setAttribute(Teleports.lastAttribute(KEY), { label, x: location.getX(), y: location.getY(), z: location.getZ(), wildernessLevel, exact: true });
}

/** The fairy ring dials, as a ring opens them, under the relic's rules. */
function ringGrant(player) {
  return {
    active: () => active(player) && (!Window.enabled(player) || Window.owns(player, ITEM_KEYS)),
    wildernessLevel: Teleports.ANY_WILDERNESS_LEVEL,
    refuse: (destination) => (Teleports.areaOpen(player, destination) ? null : Common.message("areaLocked")),
    chosen: (ring) => remember(player, ring.code, ring.destination, Teleports.ANY_WILDERNESS_LEVEL),
  };
}

function rings(player) {
  Common.api.emitCustomEvent("fairy-rings:configure", { player, location: null, relic: ringGrant(player) });
}

/** `spirit-trees:arrived` as the mushroom lands at a tree: live credits the Western Provinces task for it (234/3275 ticks 10113-10114). */
const arrivedAt = (player, tree) => () => Common.api.emitCustomEvent("spirit-trees:arrived", { player, tree });

function travelToTree(player, name, location) {
  Teleports.go(player, KEY, { label: name, location, wildernessLevel: SPIRIT_TREE_WILDERNESS_LEVEL },
    { cast: mushroomCast(), onArrival: arrivedAt(player, name) });
}

/** The spirit trees' own menu; a pick teleports with the mushroom's cast. */
function trees(player) {
  Common.api.emitCustomEvent("spirit-trees:menu", {
    player,
    relic: {
      choose: ({ name, to }) => {
        if (!Array.isArray(to)) {
          player.sendMessage(Common.message("spiritTreeUnavailable"));
          return;
        }
        travelToTree(player, name, new Common.core.Location(to[0], to[1], to[2] ?? 0));
      },
    },
  });
}

/** The code of the fairy ring in the player's own house: its last destination is the house's portal, then on inside. */
const HOUSE_CODE = "DIQ";
const intoHouse = (player) => () => Common.api.emitCustomEvent("construction:fairy-ring-travel", { player });

/** Last-destination; a spirit tree is remembered by its name, a fairy ring by its code. */
function last(player) {
  const label = player.getAttribute(Teleports.lastAttribute(KEY))?.label;
  const tree = Teleports.ask("spirit-trees:destinations", { player }).some(({ name }) => name === label);
  Teleports.goLast(player, KEY, { cast: mushroomCast(), onArrival: tree ? arrivedAt(player, label) : label === HOUSE_CODE ? intoHouse(player) : null });
}

/** The tool leprechauns, each named after the nearest fairy ring (ours: they have no names of their own). */
function leprechaunList() {
  if (leprechauns) return leprechauns;
  const { Location } = Common.core;
  const ringList = Teleports.ask("fairy-rings:destinations");
  leprechauns = Teleports.spawnsNamed("Tool Leprechaun").map((spawn) => {
    const location = new Location(spawn.x, spawn.y, spawn.level ?? 0);
    const nearest = ringList.reduce((best, ring) => {
      const distance = Math.hypot(ring.location.getX() - spawn.x, ring.location.getY() - spawn.y);
      return !best || distance < best.distance ? { ring, distance } : best;
    }, null);
    const place = nearest?.ring.name.split(":").pop().trim() || `${spawn.x}, ${spawn.y}`;
    return { label: Common.message("leprechaunNear", { place }), location };
  }).sort((a, b) => a.label.localeCompare(b.label));
  // Several share a nearest ring: number the repeats so no two entries read alike.
  const seen = new Map();
  for (const leprechaun of leprechauns) {
    const n = (seen.get(leprechaun.label) ?? 0) + 1;
    seen.set(leprechaun.label, n);
    if (n > 1) leprechaun.label += ` (${n})`;
  }
  return leprechauns;
}

/** The leprechauns in the menu interface; one in a locked area is struck through. */
function tools(player) {
  Teleports.listMenu(player, Common.message("leprechaunsTitle"), leprechaunList().map((leprechaun) => ({
    label: leprechaun.label,
    locked: !Teleports.areaOpen(player, leprechaun.location),
    choose: () => Teleports.go(player, KEY, leprechaun, { cast: mushroomCast() }),
  })));
}

function teleport(player) {
  Teleports.menu(player, Common.message("fairyMushroomTitle"), [
    [Common.message("fairyRingsOption"), () => rings(player)],
    [Common.message("spiritTreesOption"), () => trees(player)],
    [Common.message("leprechaunsOption"), () => tools(player)],
  ]);
}

function ringEntries(player) {
  const entries = Teleports.ask("fairy-rings:destinations").map(({ code, name, location }) => ({
    code, label: `${code} - ${name}`, location,
  }));
  if (!entries.some(({ code }) => code === HOUSE_CODE)) {
    entries.push({ code: HOUSE_CODE, label: "DIQ - Player-owned house" });
  }
  return entries.sort((a, b) => a.code.localeCompare(b.code)).map(entry => ({
    ...entry, choose: () => Common.api.emitCustomEvent("fairy-rings:relic-travel", {
      player, code: entry.code, relic: ringGrant(player),
    }),
  }));
}

function treeEntries(player) {
  return Teleports.ask("spirit-trees:destinations", { player }).map(({ name, location }) => ({
    label: name, location,
    choose: () => {
      const tree = Teleports.ask("spirit-trees:destinations", { player }).find(entry => entry.name === name);
      if (!tree) return player.sendMessage(Common.message("spiritTreeUnavailable"));
      travelToTree(player, name, tree.location);
    },
  }));
}

const CATEGORIES = [
  ["Fairy rings", ringEntries],
  ["Spirit trees", treeEntries],
  ["Tool leprechauns", player => leprechaunList().map(entry => ({
    ...entry, choose: () => Teleports.go(player, KEY, entry, { cast: mushroomCast() }),
  }))],
];

function picker(player, category) {
  const shortcuts = [];
  if (player.getAttribute(Teleports.lastAttribute(KEY))) {
    shortcuts.push({ label: "Last destination", choose: () => last(player) });
  }
  if (!category || category === "Fairy rings") shortcuts.push({ label: "Open fairy ring dials", choose: () => rings(player) });
  const groups = CATEGORIES.filter(([name]) => !category || name === category).map(([name, entries]) => [name, entries(player)]);
  Window.open(player, category ?? Common.message("fairyMushroomTitle"), [[null, shortcuts], ...groups], active, ITEM_KEYS);
}

function menu(player, legacy, category) {
  if (Window.enabled(player)) picker(player, category);
  else legacy(player);
}

/** An option's handler for the relic's owner; anyone else's click goes on to the game's own (false). */
function only(fn) {
  return (event) => {
    if (!active(event.player)) return false;
    event.handled = true;
    fn(event.player);
  };
}

/** `league:relic-unlocked`: Fairy's Flight (or Nature's Accord) completes its quest (data `completes`, by league). */
function unlocked({ player, relic }) {
  if (!player || ![effect.key, ...(effect.aliases ?? [])].includes(relic)) return;
  const quests = effect.completes?.[Common.effectLeague(player)];
  if (quests?.length) Common.api.emitCustomEvent("league:complete-quests", { player, quests });
}

/** A permanent pick restores its travel unlock on the fresh run without giving quest rewards. */
function restorePermanentTravel({ player }) {
  if (!Common.permanentKeys(player).includes(effect.key)) return;
  const quests = effect.completes?.[Common.effectLeague(player)];
  if (quests?.length) Common.api.emitCustomEvent("league:complete-quests", { player, quests, items: false, announce: false });
}

module.exports = function attach(api) {
  effect = Common.data.effects.fairysFlight;
  api.persistAttribute(Teleports.lastAttribute(KEY), null);
  Teleports.attachMenu(api);
  api.onItemAction(effect.toolName, {
    Teleport: only(player => menu(player, teleport)),
    "Last-destination": only(last),
    "Fairy-Ring": only(player => menu(player, rings, "Fairy rings")),
    "Spirit-tree": only(player => menu(player, trees, "Spirit trees")),
    "Tool-leprechauns": only(player => menu(player, tools, "Tool leprechauns")),
  });
  api.onCustomEvent("league:relic-unlocked", unlocked);
  api.onCustomEvent("league:login", restorePermanentTravel);
};

module.exports._test = { leprechaunList, unlocked };
