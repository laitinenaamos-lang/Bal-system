# Coins (Paper 1.21.4)

Build: `mvn clean package`  ->  `target/Coins.jar` into `plugins/`. Needs Java 21.

Commands: /pay, /bal, /eco (admin), /adminpay <player> <amount> (admin, creates coins from nothing), /trade <player|accept|deny>, /givekey [amount], /key trust|untrust <player>

Shop sign (on a chest/barrel): line1 anything (becomes your name), line2 amount, line3 `B 50 S 10`, line4 item (`Diamond`, `Potion:swiftness`).
Right click = buy, shift+right = buy stack, left click = sell, shift+left = sell stack.

Admin shops (ops / `coins.admin`): look at a chest or barrel and run `/adminshop`. It puts a shop sign on it with owner `Server` and opens the sign editor.
Run `/adminshop` again while looking at the chest or sign to edit it, `/adminshop remove` to delete it. Admin shops ignore chest contents: items are created when bought, deleted when sold; coins spent are destroyed, coins paid out are created.

New players start with 500 coins (`starting-balance` in config.yml).

Scoreboard: listen to `BalanceChangeEvent` or call `CoinsPlugin.getInstance().getBalances().get(uuid)`
from your lives/reputation scoreboard. Or set `scoreboard.enabled: true` for a simple built-in "Bal:" sidebar.

Key texture: install CoinsKeyPack.zip as a resource pack (or copy its `assets/coins` folder into your own pack). `key.item-model` defaults to `coins:key`; set it to `none` for a plain tripwire hook. Keys given before the change keep their old look, run /givekey again.

The owner of a locked block can break it, which removes the lock.
