import assert from "node:assert/strict";
import { createCacheVm } from "../scripts/cache/cs2-sweep";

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
