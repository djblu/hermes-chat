# Hermes Chat

A native Android client for the Hermes Agent dashboard's password sign-in and chat API. Android 8.0 or newer is required.

## Install

1. Download the signed APK from [GitHub Releases](https://github.com/djblu/hermes-chat/releases/latest) and open it on your Android phone or tablet. If Android asks, allow APK installation from the app you used to open the file.
2. Connect your device to a network that reaches your Hermes server.
3. Open Hermes Chat, enter your Hermes server URL, and enter your existing Hermes username and password.
4. Select a session. Use **+** to choose files or pictures with Android's document picker and **Send** to submit them with your message.

Hermes decides which sessions a signed-in account can see and continue. The session list includes archived sessions and uses Hermes's cross-profile list when available. **Load more** and **Load earlier messages** page through the server's results.
Tap **+** on the Chats page to open a new chat. Hermes creates the session when you send the first message and generates its title.
Long-press a session title and choose **Yes, delete** to permanently delete that chat from Hermes.
While the session list is open, the app checks for new replies and shows an unread count beside each session. Open the conversation to clear its count.

The app encrypts the saved connection details with a key in Android Keystore and uses them to sign in again when the Hermes login expires. Use **Connection → Forget saved login** to erase the stored login. An `http://` address sends traffic without transport encryption. Use the HTTP address on your trusted LAN, or enter an HTTPS address with a certificate your Android device trusts.

Files go directly to your Hermes server when you send the message. Hermes supports image formats such as JPEG, PNG, GIF, and WebP. The app caps document uploads at 16 MiB and pictures at 25 MiB.

## Connect directly to the Hermes Gateway

Enter your Gateway Webapp URL in **Connection**, such as `http://192.168.1.50:9120` with your own server IP, and sign in with your Hermes username and password. Port 9120 is served by the Gateway itself. The standalone dashboard remains on port 9119. If you use Tailscale with the LAN address, the same subnet route must also allow port 9120.

## Fingerprint lock

On Android 11 or later, open **Connection → Turn on fingerprint lock** and confirm with an enrolled fingerprint. Hermes Chat requires a strong Android biometric when it opens or returns from the background, including from a reply notification. After enabling the lock, select **Set backup PIN** and choose 6 to 12 digits. **Use PIN** on the lock screen works even if your fingerprints change. Changing the PIN or turning off fingerprint lock requires your current PIN or fingerprint. Anyone whose strong biometric is enrolled on the phone can unlock the app.

## Reply notifications

Enable **Reply notifications** on the Connection page and allow Android notifications when prompted. Android may show a quiet **Waiting for Hermes** notice during longer replies. The app uses the live response when available and checks the saved transcript every few seconds as a backup. If Android stops live monitoring, periodic background checks remain available. Alerts show the chat title when available and omit the message text. Android can hide the title on the lock screen. If another detected reply arrives while a chat’s alert is still present, the alert shows the accumulated count.

## Answer a question from Hermes

When Hermes sends an interactive clarification to an open chat, choose from its options or type your own answer in the popup. Tap **Send answer** to continue, **Later** to keep the question under **Answer Hermes**, or **Skip** to decline it. For a question written as an ordinary chat message, reply in the composer.

## Slash commands

Type `/` at the start of the message box and keep typing to filter the list. Tap a command to fill the box, add arguments if needed, and tap **Send** to run it. The menu includes `/new`, `/stop`, commands your connected Hermes Gateway advertises for remote execution, and skills enabled for your Hermes profile. Some commands in the Hermes terminal require terminal-specific handling and are unavailable here.

## Voice in chat

Tap **Speak** to dictate. Review the transcribed message and tap **Send**. The chat shows the reply and Android reads it aloud while you have the conversation open. The app requests offline recognition when available. The installed Android speech and text-to-speech engines determine whether processing runs locally.

## Connect over Tailscale

1. In **Connection**, turn on **Use embedded Tailscale**.
2. Put the Hermes server's Tailscale IP or full MagicDNS name in **URL**, including its scheme and port. You can also use the server’s LAN address if a tailnet subnet router advertises an approved route to it and your access rules allow it.
3. Enter your normal Hermes credentials, leave the optional auth key field blank, and tap **Sign in**. On first connection, complete Tailscale's sign-in in your browser and return to Hermes Chat. If your tailnet requires device approval, approve the new `hermes-chat` device.
4. The app keeps the enrolled node identity in private storage and reconnects on later launches. As an alternative to browser sign-in, you can enter a one-off, non-ephemeral Tailscale auth key.

Hermes Chat routes its own Hermes API and WebSocket traffic through the embedded connection. It leaves other Android apps' traffic alone and needs no system VPN or separate Tailscale app. Turn the option off to connect directly on your LAN. Access rules on your tailnet still apply.

## Build

Install JDK 17, Go 1.27.4 or later, Android SDK Platform 35, Build Tools 35.0.0 and Android NDK 28.2.13676358 on Linux. The APK includes ARM64, 32-bit ARM and x86-64 transports. Set `JAVA_HOME` and `ANDROID_HOME`, then run `./build-apk.sh`. The script fetches the pinned HTTP client dependencies from Maven Central and writes a signed APK under `dist/`.

Keep the generated `.signing/` directory private and back it up to sign compatible updates. Alternatively set `HERMES_SIGNING_KEYSTORE`, `HERMES_KEYSTORE_PASSWORD` and optionally `HERMES_KEY_ALIAS` to use your own keystore.
