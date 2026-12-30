const { createWidgetGroup, TYPE_RECTANGLE, TYPE_TEXT, FLAG_OP1 } = require("../../interface/widgetGroup");
const { TYPE: LEAGUE_X } = require("../league/PrestigeState.LeagueMode");
const Common = require("./Common.LeagueRelics");
const Teleports = require("./Teleports.LeagueRelics");

const GROUP = 30027;
const MAIN_MODAL = (161 << 16) | 16;
const FRAME = 1, SEARCH_BOX = 2, SEARCH_INPUT = 3, DATA = 4, LIST = 5, SCROLLBAR = 6;
const STATUS = 7;
const BACKGROUNDS = 10, LABELS = 30, SLOTS = 14, ROW_HEIGHT = 20;
const WIDTH = 452, HEIGHT = 240, LIST_Y = 58;
const uid = component => (GROUP << 16) | component;
const labelUids = Array.from({ length: SLOTS }, (_, slot) => uid(LABELS + slot));
const windows = new WeakMap();
const enabled = player => Common.seasonOf(player) === LEAGUE_X;

function buildInterface() {
  const { widgets, add } = createWidgetGroup(GROUP);
  const rect = (x, y, width, height) => ({ rawX: x, rawY: y, rawWidth: width, rawHeight: height, width, height });
  const text = (x, y, width, height) => ({
    ...rect(x, y, width, height), type: TYPE_TEXT, fontId: 494, textColor: 0xe8ded0, textShadowed: true, yTextAlignment: 1,
  });
  const root = add(0, -1, {
    rawWidth: 18, rawHeight: 18, widthMode: 1, heightMode: 1,
    width: 494, height: 316, xPositionMode: 1, yPositionMode: 1,
  });
  add(FRAME, root, { widthMode: 1, heightMode: 1, width: 494, height: 316 });
  add(SEARCH_BOX, root, {
    ...rect(18, 32, WIDTH, 20), type: TYPE_RECTANGLE, filled: true, color: 0x2b241b,
    mouseOverColor: 0x3a3125, actions: ["Search"], flags: FLAG_OP1,
  });
  add(SEARCH_INPUT, root, { ...text(24, 32, WIDTH - 12, 20), actions: ["Search"], flags: FLAG_OP1 });
  add(DATA, root, { type: TYPE_TEXT, hidden: true, isHidden: true });
  const list = add(LIST, root, { ...rect(18, LIST_Y, WIDTH, HEIGHT), scrollWidth: WIDTH, scrollHeight: HEIGHT });
  add(SCROLLBAR, root, { ...rect(18 + WIDTH, LIST_Y, 16, HEIGHT), noClickThrough: true });
  add(STATUS, root, { ...text(18, 298, WIDTH, 14), textColor: 0xb8ab94 });
  for (let slot = 0; slot < SLOTS; slot++) {
    add(BACKGROUNDS + slot, list, {
      ...rect(0, 0, WIDTH - 2, ROW_HEIGHT - 1), type: TYPE_RECTANGLE, filled: true,
      color: 0x211b16, opacity: 32, mouseOverColor: 0x3a3125,
    });
    add(LABELS + slot, list, { ...text(6, 0, WIDTH - 10, ROW_HEIGHT - 1), actions: ["Teleport"], flags: FLAG_OP1 });
  }
  return {
    groupId: GROUP, widgets,
    search: {
      inputComponent: SEARCH_INPUT, backgroundComponent: SEARCH_BOX, dataComponent: DATA, maxLength: 48,
      placeholder: "<col=8f7f66>Search destinations...</col>", caret: "|", textTemplate: "%s",
      focusColor: 0x3a3125, blurColor: 0x2b241b,
    },
    list: {
      viewComponent: LIST, scrollbarComponent: SCROLLBAR, slotCount: SLOTS, columns: 1,
      rowHeight: ROW_HEIGHT, overscan: ROW_HEIGHT * 2, backgroundStart: BACKGROUNDS, iconStart: LABELS, labelStart: LABELS,
      textOnly: true, clickable: true, itemLabel: "%name<col=ff8b72>%detail</col>", headerLabel: "<col=ff981f>%name</col>",
    },
    status: { component: STATUS, empty: "No destinations found." },
  };
}

function owns(player, [base, worn]) {
  const ids = Common.core.ItemIdentifiers;
  return [ids[base], ids[worn]].some(id => Number.isInteger(id) &&
    (player.getInventory().contains(id) || player.getEquipment().contains(id)));
}

/** Each entry is a display label and a server-side action using the relic's usual travel checks. */
function open(player, title, groups, active, itemKeys) {
  const canUse = () => enabled(player) && active(player) && owns(player, itemKeys);
  const rows = [];
  const actions = new Map();
  for (const [group, entries] of groups) {
    if (entries.length === 0) continue;
    if (group) rows.push({ id: rows.length + 1, header: true, name: group });
    for (const { label, location, terms, choose } of entries) {
      const id = rows.length + 1;
      rows.push({ id, name: label, terms: [group, terms].filter(Boolean).join(" "),
        detail: location && !Teleports.areaOpen(player, location) ? " (locked area)" : "" });
      actions.set(id, choose);
    }
  }
  player.getPacketSender().sendInterfaceRemoval();
  windows.set(player, { actions, canUse });
  player.setInterfaceId(GROUP);
  player.getPacketSender().sendSubInterface(MAIN_MODAL, GROUP, 0, {
    postScripts: [{ scriptId: 227, args: [uid(FRAME), title] }],
  });
  player.getPacketSender().sendString(JSON.stringify(rows), uid(DATA));
}

function choose({ player, slot, opId }) {
  if (player.getInterfaceId() !== GROUP) return false;
  if (opId !== 1) return true;
  const window = windows.get(player);
  const action = window?.actions.get(slot);
  if (!action) return true;
  player.getPacketSender().sendInterfaceRemoval();
  if (window.canUse()) action();
  return true;
}

function closed({ player, interfaceId }) {
  if (interfaceId === GROUP) windows.delete(player);
}

function logout({ player }) {
  windows.delete(player);
}

function attach(api) {
  api.registerCustomInterface(buildInterface());
  api.onInterfaceActionButton(labelUids, choose);
  api.onCustomEvent("interface:closed", closed);
  api.onPlayerLogout(logout);
}

module.exports = { attach, enabled, open, owns };
