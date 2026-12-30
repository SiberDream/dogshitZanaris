# dogshitZanaris Windows launcher

Run `dogshitZanaris-Setup.exe`. Choose whether to add a desktop shortcut. Setup installs per user under `%LOCALAPPDATA%\dogshitzanaris` and opens the launcher. A Start menu shortcut is always available. The launcher opens RuneLite with the League X target preconfigured and keeps its RSProx and RuneLite data in the installation's `profile` directory.

The ZIP installer is an alternative to the single EXE. Extract the entire outer ZIP, then run `Setup.exe` with `launcher.zip` beside it. Leave the inner ZIP packed.

To play on multiple accounts, click **Launch another client** in the launcher and sign in to a different account in the new RuneLite window. Keep the launcher open until you have closed all RuneLite windows.

The installer includes Java and RSProx. RuneLite is obtained on first play through RSProx's existing launcher. The installer payload contains no game cache or gamepack, and the client uses the server's existing cache service. Sign in with your dogshitZanaris credentials.

The League X target disables RSProx session recordings. The proxy keeps a warning and error log with 1 MB rollover and up to three compressed backups. RuneLite still stores its normal cache and client files under `profile`.

## Build a package for your server

Use a Windows x64 JDK 21 and the RSProx 1.0.6 dependencies cached by the official RSProx launcher. Run the gateway build once to initialize its pinned RSProx source and license file. From the repository root, pass the startup URL and the gateway's **public** key from its startup line. Use the same URL your players can reach.

```powershell
.\runelite-gateway\windows-launcher\Build.ps1 `
  -ConfigUrl 'http://127.0.0.1:43594/gateway/jav_config.ws' `
  -GatewayPublicKey '<public modulus printed by the gateway>'
```

The installer is written to `runelite-gateway/build/windows-launcher/dogshitZanaris-Setup.exe`. The loopback URL is for local testing. Build with a reachable hostname for friends. The local build is unsigned.

## Ports

Set `GATEWAY_PORT=1337` in the repository root `.env` and restart the gateway. The game and cache use TCP 1337, and the startup configuration and world list use TSPS HTTP on 43594 by default. The launcher expects both services to be reachable. For remote clients, configure TSPS `PUBLIC_HOST` to the address they use and bind the gateway to the appropriate interface with `GATEWAY_BIND_HOST`. Port 1337 is a deployment choice. The default TSPS gateway port is 43595.
