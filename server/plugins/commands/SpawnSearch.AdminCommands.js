const { randomUUID } = require("node:crypto");
const { createWidgetGroup, FLAG_OP1, TYPE_RECTANGLE, TYPE_TEXT, TYPE_MODEL } = require("../interface/widgetGroup");
const { searchItems } = require("../tools/PlayerTools");
const Npcs = require("../tools/adminpanel/Npcs.AdminPanel");

const GROUP_ID = 30025;
const MAIN_MODAL = (161 << 16) | 16;
const PAGE_SIZE = 40;
const RETAINED_PAGES = 3;
const MAX_QUERY_LENGTH = 60;
const ACTIONS = ["Spawn 1", "Spawn 5", "Spawn 10", "Spawn X"];
const C = { ROOT: 0, FRAME: 1, SEARCH: 2, INPUT: 3, STATUS: 4, VIEW: 5, BAR: 6,
  SESSION: 7, REQUEST: 8, RESPONSE: 9, DATA: 10, BACKGROUND: 11, ICON: 12, LABEL: 13 };
const uid = component => (GROUP_ID << 16) | component;
const sessions = new WeakMap();
let api;
let pick;

function layout() {
  const { widgets, add } = createWidgetGroup(GROUP_ID);
  const root = add(C.ROOT, -1, { rawWidth: 18, rawHeight: 18, widthMode: 1, heightMode: 1,
    xPositionMode: 1, yPositionMode: 1, noClickThrough: true });
  const label = { type: TYPE_TEXT, fontId: 494, textColor: 0xe8ded0, textShadowed: true, yTextAlignment: 1 };
  add(C.FRAME, root, { widthMode: 1, heightMode: 1 });
  add(C.SEARCH, root, { type: TYPE_RECTANGLE, filled: true, color: 0x251f18, widthMode: 1, rawWidth: 48,
    rawX: 16, rawY: 34, rawHeight: 24, flags: FLAG_OP1, actions: ["Search"] });
  add(C.INPUT, root, { ...label, widthMode: 1, rawWidth: 60, rawX: 22, rawY: 34, rawHeight: 24,
    flags: FLAG_OP1, actions: ["Search"] });
  add(C.STATUS, root, { ...label, widthMode: 1, rawWidth: 44, rawX: 16, rawY: 60, rawHeight: 17, textColor: 0xffd27f });
  const view = add(C.VIEW, root, { widthMode: 1, heightMode: 1, rawWidth: 52, rawHeight: 96,
    rawX: 16, rawY: 80, width: 442, height: 220 });
  add(C.BAR, root, { rawWidth: 16, rawX: 16, rawY: 80, rawHeight: 96, xPositionMode: 2, heightMode: 1, noClickThrough: true });
  for (const component of [C.SESSION, C.REQUEST, C.RESPONSE, C.DATA]) {
    add(component, root, { type: TYPE_TEXT, hidden: true, isHidden: true });
  }
  add(C.BACKGROUND, view, { type: TYPE_RECTANGLE, rawHeight: 30, filled: true, color: 0x30281e, hidden: true });
  add(C.ICON, view, { type: TYPE_MODEL, rawX: 4, rawWidth: 30, rawHeight: 28, modelZoom: 380, rotationX: 160, hidden: true });
  add(C.LABEL, view, { ...label, rawX: 42, rawHeight: 30, hidden: true });
  return { groupId: GROUP_ID, widgets,
    search: { backgroundComponent: C.SEARCH, inputComponent: C.INPUT, dataComponent: C.DATA,
      maxLength: MAX_QUERY_LENGTH, placeholder: "Search by name or ID", caret: "|",
      socket: { sessionComponent: C.SESSION, requestComponent: C.REQUEST, responseComponent: C.RESPONSE,
        minimumLength: 2, allowNumeric: true, pageSize: PAGE_SIZE, retainedPages: RETAINED_PAGES,
        idle: "Enter a name or ID. Right-click a result for quantities." } },
    list: { viewComponent: C.VIEW, scrollbarComponent: C.BAR, columns: 1, rowHeight: 30, slotCount: 1,
      backgroundStart: C.BACKGROUND, iconStart: C.ICON, labelStart: C.LABEL, labelXWithoutIcon: 42,
      clickable: true, leafActions: ACTIONS, itemLabel: "%name <col=beab8a>(%detail)</col>" },
    status: { component: C.STATUS, matches: "%total results. Right-click for quantities.",
      empty: "No matching results.", loading: "Searching..." },
  };
}

function allowed(player, kind) {
  return api.core.PluginManager.playerHasCommandRights(player, kind === "npc" ? "npcs" : "items");
}

function active(player) {
  const state = sessions.get(player);
  return state && player.getInterfaceId() === GROUP_ID && allowed(player, state.kind) ? state : null;
}

function matches(kind, query) {
  return kind === "npc" ? Npcs.search(api.core, query, Infinity) : searchItems(api.core, query);
}

function sendPage(player, state, offset) {
  const rows = state.matches.slice(offset, offset + PAGE_SIZE).map(record => {
    if (!state.rowIds.has(record.id)) state.rowIds.set(record.id, state.rowIds.size + 1);
    const id = state.rowIds.get(record.id);
    const portrait = state.kind === "npc"
      ? { npc: record.id, npcFullBody: !api.core.CacheDefinitions.getNpc(record.id).chatheadModelIds?.length }
      : { icon: record.id };
    return { id, name: String(record.name).replace(/[<>]/g, ""), detail: String(record.id),
      ...portrait, recordId: record.id };
  });
  state.pages.set(offset, rows);
  const nearest = [...state.pages.keys()].sort((a, b) => Math.abs(a - offset) - Math.abs(b - offset));
  for (const old of nearest.slice(RETAINED_PAGES)) state.pages.delete(old);
  player.getPacketSender().sendString(JSON.stringify({
    session: state.token, sequence: state.sequence, query: state.query, offset, pageSize: PAGE_SIZE,
    total: state.matches.length, rows,
  }), uid(C.RESPONSE));
}

function open(player, kind, query = "") {
  const state = { kind, query: query.slice(0, MAX_QUERY_LENGTH), token: randomUUID(), sequence: 0,
    rowIds: new Map(), pages: new Map(), matches: [] };
  state.matches = matches(kind, state.query);
  sessions.set(player, state);
  player.setInterfaceId(GROUP_ID);
  const sender = player.getPacketSender();
  sender.sendSubInterface(MAIN_MODAL, GROUP_ID, 0, {
    postScripts: [{ scriptId: 227, args: [uid(C.FRAME), kind === "npc" ? "NPC Search" : "Item Search"] }],
  });
  sender.sendString(state.token, uid(C.SESSION));
  sender.sendString(state.query, uid(C.INPUT));
  sendPage(player, state, 0);
}

function widgetAction(event) {
  const { player, packet } = event;
  if (packet.widgetId !== uid(C.REQUEST) || packet.type !== "widget_action") return;
  event.handled = true;
  const state = active(player);
  if (!state || packet.opId !== 1 || typeof packet.target !== "string" || packet.target.length > 220) return;
  let request;
  try { request = JSON.parse(packet.target); } catch { return; }
  if (request?.session !== state.token || !Number.isSafeInteger(request.sequence) || request.sequence < state.sequence ||
    typeof request.query !== "string" || request.query.length > MAX_QUERY_LENGTH || /[^ -~]/.test(request.query) ||
    !Number.isSafeInteger(request.offset) || request.offset < 0 || request.offset % PAGE_SIZE !== 0) return;
  if (request.sequence > state.sequence) {
    if (request.offset !== 0) return;
    state.sequence = request.sequence;
    state.query = request.query;
    state.matches = matches(state.kind, state.query);
    state.pages.clear();
  } else if (request.query !== state.query) return;
  if (request.offset === 0 || request.offset < state.matches.length) sendPage(player, state, request.offset);
}

function select({ player, slot, opId }) {
  const state = active(player);
  if (!state || !Number.isInteger(opId) || opId < 1 || opId > ACTIONS.length) return true;
  const row = [...state.pages.values()].flat().find(candidate => candidate.id === slot);
  if (row) pick(player, state.kind, row.recordId, opId, () => active(player) === state);
  return true;
}

function closed({ player, interfaceId }) {
  if (interfaceId === GROUP_ID) sessions.delete(player);
}

function isNative(player) {
  return api !== undefined && player.getAttribute(api.core.NATIVE_CLIENT_ATTRIBUTE) === true;
}

function attach(pluginApi, onPick) {
  api = pluginApi;
  pick = onPick;
  api.registerCustomInterface(layout());
  api.onCustomEvent("player:widget-action", widgetAction);
  api.onInterfaceActionButton(uid(C.LABEL), select);
  api.onCustomEvent("interface:closed", closed);
}

module.exports = { attach, open, isNative };
