# AnarchyPhase (Paper 1.21.11, Java 21)
## Build
Locally: `mvn package` -> `target/AnarchyPhase-1.0.0.jar`.
Without installing anything: upload the folder to a GitHub repository, open "Actions" -> "build" -> download the jar under "Artifacts".
Copy the jar into `plugins/` and restart the server.

## Discord alerts
1. Create a bot at discord.com/developers/applications and invite it to your server.
2. Start the server once, then paste the bot token into plugins/AnarchyPhase/discord-token.txt and restart.
3. Players: /discord link <user ID>, then /discord verify <code>.

## Commands
/admin (configuration menu)
/ap [reload | phase on|off|auto | set <path> <value>]
/claim [menu|info|rename|leave|mainchunk|protection|deposit|withdraw], /unclaim
/area [create|extend|remove|rename|merge|trust|untrust|info]
/trade selling|orders|services|search|remove, /sell, /order, /service
/raidlog [search] [page] (admins)
/trust /untrust /promote /demote <player>, /raid, /home, /msg, /r

/region transfer <player> [region], /region leave <region>, /accept, /deny
/claim auto, /borders show|hide

## Portable Stable
Saddle in the middle of the crafting table, eight diamonds around it.
