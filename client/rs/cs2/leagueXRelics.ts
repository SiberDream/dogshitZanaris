import { Opcodes as O } from "./Opcodes";
import type { Script } from "./Script";

/** Match the gateway's LeagueXRelics: nine selections and nine columns in the wide layout. */
export function applyLeagueXRelics(script: Script): void {
    if (![3697, 3180, 3189, 7744].includes(script.id)) return;
    const ops: number[] = [], args: number[] = [];
    const labels = new Map<string, number>();
    const branches: [number, string][] = [];
    const op = (code: number, arg = 0) => { ops.push(code); args.push(arg); };
    const push = (n: number) => op(O.ICONST, n);
    const branch = (code: number, label: string) => { branches.push([ops.length, label]); op(code); };
    const label = (name: string) => { labels.set(name, ops.length); };
    let columnsLocal = -1;
    if (script.id === 3189) {
        // The wide preset assigns font 495 and eight visible columns. Replace only
        // that constant with an extra local, keeping every stock relative jump intact.
        const at = script.instructions.findIndex((code, i) => code === O.ICONST && script.intOperands[i] === 495
            && script.instructions[i + 1] === O.ISTORE && script.intOperands[i + 1] === 48
            && script.instructions[i + 2] === O.ICONST && script.intOperands[i + 2] === 8
            && script.instructions[i + 3] === O.ISTORE && script.intOperands[i + 3] === 49);
        if (at < 0) throw new Error("Unexpected relic grid wide layout");
        columnsLocal = script.localIntCount++;
        script.instructions[at + 2] = O.ILOAD;
        script.intOperands[at + 2] = columnsLocal;
        push(8); op(O.ISTORE, columnsLocal);
    }
    // Virtual enum 204000 is Reloaded's too; only the nine-tier catalog takes this path.
    push(204000); op(O.ENUM_GETOUTPUTCOUNT); push(9); branch(O.IF_ICMPNE, "stock");
    if (script.id === 7744) {
        // This sizing helper is shared: widen only the relic frame, by one column.
        op(O.ILOAD, 0); push((655 << 16) | 1); branch(O.IF_ICMPNE, "stock");
        op(O.GET_VARC_INT, 988); push(1); branch(O.IF_ICMPEQ, "medium");
        op(O.GET_VARC_INT, 988); push(2); branch(O.IF_ICMPLT, "stock");
        op(O.GET_VARC_INT, 988); push(3); branch(O.IF_ICMPGT, "stock");
        push(810); push(655 << 16); op(O.IF_GETWIDTH); op(O.MIN); push(470); branch(O.JUMP, "size");
        label("medium"); push(675); push(655 << 16); op(O.IF_GETWIDTH); op(O.MIN); push(392);
        label("size"); push(0); push(0); op(O.ILOAD, 0); op(O.IF_SETSIZE);
        op(O.ILOAD, 1); op(O.INVOKE, 1785); op(O.RETURN);
    } else if (script.id === 3189) {
        push(9); op(O.ISTORE, columnsLocal);
    } else if (script.id === 3697) {
        op(O.ILOAD, 0); push(204100); branch(O.IF_ICMPLT, "stock");
        op(O.ILOAD, 0); push(204127); branch(O.IF_ICMPGE, "stock");
        op(O.GET_VARP, 6399); op(O.ILOAD, 0); push(204100); op(O.SUB); op(O.TESTBIT); op(O.RETURN);
    } else {
        // The highest tier for flag 0 = 1; otherwise the next unchosen tier or its predecessor.
        op(O.ILOAD, 0); push(1); branch(O.IF_ICMPNE, "scan");
        push(204018); op(O.RETURN);
        label("scan"); push(0); op(O.ISTORE, 8); push(-1); op(O.ISTORE, 5);
        label("loop"); op(O.ILOAD, 8); push(9); branch(O.IF_ICMPGE, "none");
        push(204010); op(O.ILOAD, 8); op(O.ADD); op(O.ISTORE, 4);
        op(O.GET_VARP, 2615); op(O.ILOAD, 4); push(877); op(O.STRUCT_PARAM); branch(O.IF_ICMPLT, "limit");
        op(O.ILOAD, 4); op(O.ISTORE, 5);
        op(O.GET_VARP, 6402); op(O.ILOAD, 8); op(O.TESTBIT); push(0); branch(O.IF_ICMPEQ, "current");
        op(O.ILOAD, 8); push(1); op(O.ADD); op(O.ISTORE, 8); branch(O.JUMP, "loop");
        label("limit"); op(O.ILOAD, 1); push(0); branch(O.IF_ICMPEQ, "previous");
        label("current"); op(O.ILOAD, 4); op(O.RETURN);
        label("previous"); op(O.ILOAD, 5); op(O.RETURN);
        label("none"); push(-1); op(O.RETURN);
    }
    label("stock");
    for (const [index, target] of branches) args[index] = labels.get(target)! - index - 1;
    script.instructions = Int32Array.from([...ops, ...script.instructions]);
    script.intOperands = Int32Array.from([...args, ...script.intOperands]);
    script.stringOperands = [...ops.map(() => null), ...script.stringOperands];
    const longs = new BigInt64Array(script.instructions.length);
    longs.set(script.longOperands, ops.length);
    script.longOperands = longs;
}
