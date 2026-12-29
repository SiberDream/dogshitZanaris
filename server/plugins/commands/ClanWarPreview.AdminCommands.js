const { createWidgetGroup, TYPE_RECTANGLE, TYPE_TEXT } = require("../interface/widgetGroup");

const GROUP_ID = 30026;
const MAIN_MODAL = (161 << 16) | 16;
const C = { ROOT: 0, FRAME: 1, AREA: 2, BACKDROP: 3, POSITION: 4, MARKER: 5 };
const uid = component => (GROUP_ID << 16) | component;

function layout() {
  const { widgets, add } = createWidgetGroup(GROUP_ID);
  const root = add(C.ROOT, -1, { rawWidth: 18, rawHeight: 18, widthMode: 1, heightMode: 1,
    xPositionMode: 1, yPositionMode: 1, noClickThrough: true });
  add(C.FRAME, root, { widthMode: 1, heightMode: 1 });
  const area = add(C.AREA, root, { rawX: 14, rawY: 57, rawWidth: 28, rawHeight: 70,
    widthMode: 1, heightMode: 1 });
  add(C.BACKDROP, area, { type: TYPE_RECTANGLE, widthMode: 1, heightMode: 1, filled: true, color: 0x251f18 });
  add(C.POSITION, root, { type: TYPE_TEXT, rawX: 16, rawY: 34, rawWidth: 32, rawHeight: 20, widthMode: 1,
    fontId: 494, textColor: 0xffd27f, yTextAlignment: 1 });
  add(C.MARKER, area, { type: TYPE_TEXT, rawWidth: 16, rawHeight: 16,
    fontId: 496, textColor: 0xff433b, xTextAlignment: 1, yTextAlignment: 1, textShadowed: true, text: "X" });
  return { groupId: GROUP_ID, widgets };
}

function open(player, x, y) {
  player.setInterfaceId(GROUP_ID);
  const sender = player.getPacketSender();
  sender.sendSubInterface(MAIN_MODAL, GROUP_ID, 0, {
    postScripts: [{ scriptId: 227, args: [uid(C.FRAME), "Clan War Marker"] }],
  });
  sender.sendString(`X: ${x}   Y: ${y}`, uid(C.POSITION));
  sender.sendInterfaceComponentMoval(x, y, uid(C.MARKER));
}

module.exports = { layout, open };
