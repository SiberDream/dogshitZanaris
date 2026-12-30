import { Opcodes } from "./Opcodes";
import type { Script } from "./Script";

const LEAGUE_TASK_COMPLETE = 9470;
const STOCK_TASK_POSITIONS = 1984;
// League X's taskCompletionVarps in league-variants.json. The RuneLite gateway uses it too.
const LEAGUE_X_COMPLETION_VARPS = [6398, 6400, 6401];
const BITS_PER_VARP = 32;

/** Look up each appended completion word. Stock tasks keep their existing CS2 path. */
export function applyLeagueTaskCompletion(script: Script): void {
    if (script.id !== LEAGUE_TASK_COMPLETE || script.instructions[0] !== Opcodes.ILOAD
        || script.instructions[1] !== Opcodes.ICONST || script.intOperands[1] !== BITS_PER_VARP) return;

    const prefix = [Opcodes.ILOAD, Opcodes.ICONST, Opcodes.IF_ICMPLT];
    const operands = [0, STOCK_TASK_POSITIONS, LEAGUE_X_COMPLETION_VARPS.length * 9];
    for (const [word, varp] of LEAGUE_X_COMPLETION_VARPS.entries()) {
        const start = STOCK_TASK_POSITIONS + word * BITS_PER_VARP;
        prefix.push(
            Opcodes.ILOAD, Opcodes.ICONST, Opcodes.IF_ICMPGE,
            Opcodes.GET_VARP, Opcodes.ILOAD, Opcodes.ICONST, Opcodes.SUB, Opcodes.TESTBIT, Opcodes.RETURN,
        );
        operands.push(0, start + BITS_PER_VARP, 6, varp, 0, start, 0, 0, 0);
    }
    script.instructions = Int32Array.from([...prefix, ...script.instructions]);
    script.intOperands = Int32Array.from([...operands, ...script.intOperands]);
    script.stringOperands = [...prefix.map(() => null), ...script.stringOperands];
    const longs = new BigInt64Array(script.instructions.length);
    longs.set(script.longOperands, prefix.length);
    script.longOperands = longs;
}
