import assert from "node:assert/strict";
import { createCacheVm } from "../scripts/cache/cs2-sweep";

const { vm } = createCacheVm();
const vars = vm.context.varManager;
const script = vm.context.loadScript(9470);
const words = new Map([[61, 4049], [62, 6398], [63, 6400], [64, 6401]]);
const boundaries = [1983, 1984, 2015, 2016, 2047, 2048, 2079];

function completed(position: number): number {
    vm.run(script, [position]);
    assert.equal(vm.lastError, null, `task ${position}`);
    assert.equal(vm.intStackSize, 1);
    return vm.intStack[0];
}

assert.equal(completed(2080), 0, "positions beyond the extension follow the stock script");
for (const marked of boundaries) {
    for (const varp of words.values()) vars.setVarp(varp, 0);
    vars.setVarp(words.get(marked >> 5)!, 1 << (marked % 32));
    for (const position of boundaries) {
        assert.equal(completed(position), Number(position === marked), `task ${position}, bit set for ${marked}`);
    }
}
