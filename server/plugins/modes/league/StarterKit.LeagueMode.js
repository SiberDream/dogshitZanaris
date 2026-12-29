"use strict";

const Tutorial = require("../../areas/tutorialisland/Common.TutorialIsland");
const { starterKit } = require("../../areas/tutorialisland/Leave.TutorialIsland");

/** New characters get the Tutorial Island loadout in their backpack and the tutorial coins in the bank. */
function giveStarterInventory(api, player) {
  const { Item, ItemDefinition, ItemIdentifiers } = api.core;
  const inventory = player.getInventory();
  const bank = player.getBank(0);
  bank.add(new Item(ItemIdentifiers.COINS, Tutorial.BANK_COINS), false);
  for (const { id, amount } of starterKit(api)) {
    const item = new Item(id, amount);
    const carried = inventory.getAddableAmount(item);
    if (carried > 0) inventory.add(item.setAmount(carried), false);
    if (carried < amount) bank.add(new Item(ItemDefinition.unnotedId(id), amount - carried), false);
  }
  inventory.refreshItems();
}

/** The Tutorial Island kit and its 25 bank coins, in bank form. */
function starterBank(api) {
  const { Item, ItemDefinition, ItemIdentifiers } = api.core;
  const bank = [new Item(ItemIdentifiers.COINS, Tutorial.BANK_COINS)];
  for (const { id, amount } of starterKit(api)) {
    const bankId = ItemDefinition.unnotedId(id);
    const stack = bank.find(item => item.getId() === bankId && item.getAmount() + amount <= 0x7fffffff);
    if (stack) stack.incrementAmountBy(amount);
    else bank.push(new Item(bankId, amount));
  }
  return bank;
}

module.exports = { giveStarterInventory, starterBank };
