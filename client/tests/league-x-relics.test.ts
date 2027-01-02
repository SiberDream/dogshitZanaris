import assert from "node:assert/strict";
import { createCacheVm } from "../scripts/cache/cs2-sweep";
import { loadFromPayload } from "../common/gamemode/GamemodeContentStore";

const { vm } = createCacheVm();
const vars = vm.context.varManager;
const costs = [0, 500, 1100, 1800, 3100, 5500, 9800, 16800, 25000];
const enums = vm.context.enumTypeLoader;
const structs = vm.context.structTypeLoader;
const stockEnum = enums.load.bind(enums);
const stockStruct = structs.load.bind(structs);
enums.load = (id: number) => id === 204000 ? { outputCount: 9 } : stockEnum(id);
structs.load = (id: number) => id >= 204010 && id <= 204018
    ? { params: new Map([[877, costs[id - 204010]]]) } : stockStruct(id);

const owned = vm.context.loadScript(3697);
const nextTier = vm.context.loadScript(3180);
function run(script: any, args: number[]): number {
    vm.run(script, args);
    assert.equal(vm.lastError, null);
    assert.equal(vm.intStackSize, 1);
    return vm.intStack[0];
}

for (const bit of [0, 1, 2, 21, 24, 25, 26]) {
    vars.setVarp(6399, 1 << bit);
    for (const candidate of [0, 1, 2, 21, 24, 25, 26]) {
        assert.equal(run(owned, [204100 + candidate]), Number(bit === candidate), `permanent or run relic ${candidate}`);
    }
}
assert.equal(run(nextTier, [1, 0]), 204018, "T9 is the highest tier");
for (let tier = 0; tier < 9; tier++) {
    vars.setVarp(6402, (1 << tier) - 1);
    vars.setVarp(2615, costs[tier]);
    assert.equal(run(nextTier, [0, 0]), 204010 + tier, `next unchosen T${tier + 1}`);
    vars.setVarp(6402, (1 << (tier + 1)) - 1);
    assert.equal(run(nextTier, [0, 0]), tier === 8 ? -1 : 204010 + tier, `highest affordable chosen T${tier + 1}`);
    if (tier < 8) assert.equal(run(nextTier, [0, 1]), 204011 + tier, "next unaffordable tier");
}

// Other seasons retain the stock eight-tier path.
enums.load = stockEnum;
structs.load = stockStruct;
vars.setVarbit(10032, 4);
vars.setVarp(3717, (1 << 30));
assert.equal(run(nextTier, [1, 0]), 1143, "stock Reloaded still uses its cache's last tier struct");
console.log("League X nine-tier selection and progression scripts passed.");

// Drive the actual cache's relic window with nine tiers of three cache-backed relics.
const lookup = (row: any, key: number) => row.intValues[row.keys.indexOf(key)];
const leagueId = lookup(stockEnum(2670), 4);
const league = stockStruct(leagueId).params;
const firstTier = stockStruct(stockEnum(league.get(870)).intValues[0]).params;
const templates = stockEnum(firstTier.get(878)).intValues.map((id: number) => stockStruct(id).params);
const rows: any[] = [{ structId: leagueId, params: { ...Object.fromEntries(league), 870: 204000 } }];
const lists: any[] = [{ enumId: 204000, valueType: "J", defaultValue: -1,
    entries: costs.map((_, tier) => [tier, 204010 + tier]) }];
costs.forEach((cost, tier) => {
    rows.push({ structId: 204010 + tier, params: { 877: cost, 878: 204030 + tier } });
    const entries = templates.map((params: Map<number, any>, slot: number) => {
        const id = 204100 + tier * 3 + slot;
        rows.push({ structId: id, params: { ...Object.fromEntries(params), 885: tier } });
        return [slot + 1, id];
    });
    lists.push({ enumId: 204030 + tier, valueType: "J", defaultValue: -1, entries });
});

function grid(width: number, height: number) {
    const { vm } = createCacheVm();
    const wm = vm.context.widgetManager;
    const errors: unknown[] = [];
    vm.logError = (error: unknown) => errors.push(error);
    wm.osrsClient = { camera: { computeViewportMetricsForSize: (w: number, h: number) => ({ viewportWidth: w, viewportHeight: h }) } };
    wm.onLoadListener = (_: number, widget: any) => vm.runScriptEvent({ args: widget.onLoad, widget });
    wm.onResizeInvoker = (widget: any) => vm.invokeEventHandler(widget, "onResize");
    wm.onResizeListener = (_: number, widget: any) => vm.runScriptEvent({ args: widget.onResize, widget });
    wm.onSubChangeInvoker = (widget: any) => vm.invokeEventHandler(widget, "onSubChange");
    wm.resize(width, height);
    wm.setRootInterface(161);
    vm.context.varManager.setVarbit(10032, 4);
    vm.context.varManager.setVarp(2615, 27920);
    vm.run(vm.context.loadScript(917), [-1, -3]);
    wm.openSubInterface((161 << 16) | 16, 655, 0);
    const root = wm.getWidgetByUid(655 << 16);
    wm.ensureLayout(root);
    vm.runScriptEvent({ args: root.onTimer, widget: root });
    wm.validateAllLayouts();
    const frame = wm.getWidgetByUid((655 << 16) | 1);
    const viewport = wm.getWidgetByUid((655 << 16) | 14);
    const clicks = wm.getWidgetByUid((655 << 16) | 22);
    wm.ensureLayout(frame);
    wm.ensureLayout(clicks);
    wm.ensureLayout(viewport);
    const children = clicks.children.filter(Boolean);
    for (const child of children) wm.ensureLayout(child);
    assert.deepEqual(errors, []);
    return { frame, viewport, clicks, children };
}

loadFromPayload({ gamemodeId: "server", datasets: [
    { key: "structOverrides", rows }, { key: "enumOverrides", rows: lists },
] });
for (const [width, height, expectedWidth] of [[1400, 900, 810], [1000, 750, 675], [950, 750, 658]]) {
    const { frame, viewport, clicks, children } = grid(width, height);
    assert.equal(frame.width, expectedWidth, "the frame grows by one column");
    assert.equal(children.length, 27, "every relic retains its clickzone");
    assert.equal(new Set(children.map((child: any) => child.rawX)).size, 9, "nine tier columns");
    assert.ok(children.every((child: any) => child.rawX + child.width <= clicks.width), "Tier 9 fits without scrolling");
    assert.ok(clicks.width <= viewport.width, "the full grid fits inside the visible area");
}
const compact = grid(765, 503);
assert.equal(compact.frame.width, 480, "compact mode keeps its readable layout");
assert.equal(new Set(compact.children.map((child: any) => child.rawX)).size, 9);
assert.ok(compact.clicks.width > compact.viewport.width, "compact mode can still scroll");
loadFromPayload({ gamemodeId: "server", datasets: [
    { key: "structOverrides", rows: [] }, { key: "enumOverrides", rows: [] },
] });
const stock = grid(1400, 900);
assert.equal(stock.frame.width, 720, "other seasons keep their original window size");
console.log("League X nine-column relic window passed, including compact and other-season layouts.");
