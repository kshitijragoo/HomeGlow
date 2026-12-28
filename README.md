# Home Glow

A native Android remote for PC lighting, built on [OpenRGB](https://openrgb.org/).

Pick a colour, adjust the brightness or choose a scene from your phone. A small Python bridge talks to a persistent local OpenRGB engine, so it does not detect the hardware again for every change.

[Project portfolio](https://hansdevapps.com/#project/home-glow)

<img src="docs/home-glow.png" alt="Home Glow's colour wheel, scenes and draft-versus-applied colour preview" width="300">

## Features

- Native Java Android UI with an accessible hue/saturation wheel, hex entry, brightness controls and scenes.
- Separate draft and applied state, with explicit Apply and Off controls.
- Sleep, Original rainbow/cycling, Blue and Mint scenes.
- Token authentication plus a one-phone public-key allowlist. The phone's signing key is generated inside Android Keystore.
- Signed requests cover timestamp, nonce, method, path and body hash; SQLite keeps replay protection across restarts.
- Optional dedicated userspace Tailscale node and Funnel endpoint, with phone authorization still enforced by the bridge.
- Signed APK updates with size/hash/package/version/signing-key checks, background downloads and interrupted-transfer resume.

OpenRGB controls the hardware. OpenAI is not a runtime dependency. This is an independent client, not an official OpenRGB application.

## Status and hardware scope

This started as a personal hardware project. The supplied controller adapter targets an ASUS PRIME B550M-A addressable header and two ENE DRAM controllers. Static colours and native Rainbow modes were tested on that setup. Other OpenRGB devices require adapting the selectors, expected controller count and readback checks in `bridge/server.py` and `bridge/wait_openrgb.py`.

The tested fan-header size is 1; it is a successful configuration for that particular hub, not a measured LED count or a general recommendation. Back up your working OpenRGB configuration first. Original selects native Rainbow mode; it does not reconstruct an unknown previous hardware state. Brightness scales RGB channels and is not a calibrated brightness percentage. Fan speed is never changed.

In the original installation, bridge responses fell from roughly eight seconds to 0.06–0.08 seconds after keeping OpenRGB running. These are measured server responses on one PC, not a latency guarantee for other hardware or networks. The screenshot shows an earlier home-LAN UI build.

## Architecture

```text
Android app → HTTPS → optional dedicated Tailscale Funnel
                         ↓ loopback only
                    Python bridge → local OpenRGB SDK → lights
```

The SDK stays on localhost. Every lighting command is checked against a separate engine snapshot before success is reported. The public URL can be reached by other clients, but API access requires the token and the approved phone's signature. No endpoint, token, phone approval, TLS private key, Tailscale state, signing key or personal handover is supplied in this repository.

## Set up your own deployment

Requirements: Linux/systemd, OpenRGB 1.1 with working device permissions, Python 3.12, OpenSSL, `cryptography`, Java 17, Android SDK 36/build-tools, and optionally matching Tailscale CLI/daemon binaries.

1. Clone into your preferred directory and install `bridge/requirements.txt` in your Python environment. Ensure systemd uses the Python environment containing those dependencies.
2. Confirm your lights work through OpenRGB and copy a known-good configuration. Review the hardware-specific adapter before controlling other devices.
3. Start and authorize a dedicated Tailscale node if using Funnel. `bridge/home-glow-tailscaled.service.in` is a template. Replace `@PROJECT_ROOT@` in service templates with the absolute checkout path; review executable locations and the OpenRGB engine's PATH. Enable the generated user units with `systemctl --user`. The CLI wrapper uses a separate runtime socket.
4. Generate your private deployment files:

   ```sh
   python3 bridge/provision.py \
     --host 192.168.1.100 \
     --subnet 192.168.1.0/24 \
     --source-config /path/to/tested-openrgb-config \
     --endpoint https://home-glow.YOUR-TAILNET.ts.net
   ```

   Substitute your real LAN address and authenticated node hostname. These are examples. The generator creates `.runtime/`, a private TLS certificate, a random token, your own APK signing key, build-time Android endpoints and network-security resources. Existing credentials are retained on subsequent runs. Keep a private backup of your signing key to issue app updates.

5. Set `ANDROID_HOME` and `JAVA_HOME`, and put your SDK path in ignored `android/local.properties` (`sdk.dir=/path/to/sdk`). Run `./build-android.sh`. It builds/lints a signed APK and publishes it to your private local update directory. Transfer `dist/HomeGlow.apk` to your phone.
6. Enable the engine and bridge units. Review OpenRGB's [device-permission instructions](https://openrgb.org/udev.html); do not run the application as root or grant broad device access to everyone.
7. On your PC run `python3 bridge/authorize_phone.py`. While on home Wi-Fi, enter your token and use **Connection → Authorize this phone** with the one-time code. Initial approval is not accepted through the internet proxy. The code expires in 30 minutes and is consumed once.
8. After approval, the bridge can publish through its dedicated node. Your phone does not need Tailscale open when using Funnel. Ordinary signed app updates retain its key and token; a full reinstall requires a new approval.

The service templates intentionally need local review. They are not an installer for every distribution, network or lighting controller. Do not commit generated configuration or distribute an APK built for somebody else's private endpoint.

## Security and recovery

The bridge pins one approved P-256 public key. Knowing the bearer token alone does not authorize another device. Initial enrollment also requires the owner-generated code and proof of possession of the new phone key. Concurrent enrollment cannot consume a code twice. `python3 bridge/authorize_phone.py --replace` explicitly revokes the previous phone and starts replacement approval.

Android disables backup/device transfer for app data. The Keystore key is not exported, and TLS/hostname verification is kept enabled. Update downloads do not follow arbitrary URLs or redirects.

Funnel makes a URL internet-reachable; it does not make a compromised PC or phone safe. Device-key authentication is an application allowlist, not a network firewall. System privileges, physical device access and your Tailscale account remain separate trust boundaries. See [SECURITY.md](SECURITY.md).

## Development and tests

Use a clean checkout for disposable test fixtures:

```sh
python3 tests/prepare_fixtures.py
python3 -m unittest discover -s tests -v
mkdir -p .runtime/classes
javac -d .runtime/classes .runtime/BuildConfig.java \
  android/app/src/main/java/home/glow/ApiEndpoint.java tests/ApiEndpointCheck.java
java -cp .runtime/classes home.glow.ApiEndpointCheck
```

The fixture helper refuses to overwrite an existing deployment. Tests mock hardware; they do not establish physical compatibility. An optional GitHub Actions template in `docs/ci-workflow.yml.example` runs the Python and endpoint-policy tests without real device credentials. Copy it to `.github/workflows/tests.yml` using a GitHub login with workflow permissions to enable CI. Android instrumentation tests additionally require deliberately prepared APK fixtures and an emulator.

## License

MIT for the Home Glow code. OpenRGB and Tailscale are separate projects with their own licenses. No OpenRGB executable, Tailscale credentials or personal APK is bundled. See [THIRD_PARTY.md](THIRD_PARTY.md).
