import { sendChat } from "../../network/ServerConnection";

const COMMANDS = new Map([["t", "teleports"], [";", "teleports"], ["/", "commands"], ["h", "home"]]);

/** In-game shortcuts send the same packets as typed chat commands. */
export function handleCommandShortcut(event: KeyboardEvent, loggedIn: boolean): boolean {
    if (!loggedIn || !event.ctrlKey || event.altKey || event.shiftKey || event.metaKey || event.isComposing) return false;
    const command = COMMANDS.get(event.key.toLowerCase());
    if (!command) return false;
    const target = event.target as HTMLElement | null;
    if (target?.closest?.("input, textarea, select, [contenteditable]:not([contenteditable=false])")) return false;
    event.preventDefault();
    event.stopImmediatePropagation();
    if (!event.repeat) sendChat(`::${command}`);
    return true;
}
