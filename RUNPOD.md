# Building the weather widget APK on RunPod

Two scripts:

| Script | Runs on | What it does |
| --- | --- | --- |
| `build_apk.sh` | your Mac | Uploads the project, builds it on the pod, downloads the APK |
| `setup_android_sdk.sh` | the pod | Installs Java and the Android SDK. `build_apk.sh` runs it for you when needed |

Keep this folder's layout as it is: `build_apk.sh` expects `setup_android_sdk.sh`
and the `weather-widget/` project folder next to it.

## 1. Create the pod

- **No GPU needed.** A CPU pod is enough. Pick one with **4 or more vCPUs and 8 GB
  or more of RAM**. The first build takes a few minutes; later builds take seconds.
- **It needs a public IP with TCP port 22 exposed.** RunPod's basic SSH
  (`ssh.runpod.io`) can't transfer files. Official templates such as
  "Runpod PyTorch" or a plain Ubuntu template with SSH set up already work.
- **Give it a volume (`/workspace`) of 10 GB or more.** The SDK and Gradle's cache
  go there, so they survive stopping and restarting the pod.
- **Add your Mac's SSH public key** (`~/.ssh/id_ed25519.pub`) in RunPod's account
  settings before starting the pod.

## 2. Find the SSH address

In the pod's **Connect** menu, under **Direct TCP Ports** / **SSH over exposed TCP**,
you'll see something like:

```
TCP port -> 203.0.113.10:12345 -> :22
```

That's `--host 203.0.113.10 --port 12345`.

## 3. Build

```bash
cd path/to/this/folder
chmod +x build_apk.sh setup_android_sdk.sh      # first time only
./build_apk.sh --host 203.0.113.10 --port 12345
```

The APK is saved in `./dist/weather-widget-debug.apk`, plus a timestamped copy.

Useful options:

| Option | What it does |
| --- | --- |
| `--key ~/.ssh/other_key` | Use a specific SSH key |
| `--install` | Install on a phone connected to your Mac by USB (needs `adb`: `brew install android-platform-tools`) |
| `--clean` | Build from scratch |
| `--setup` | Rerun the SDK setup on the pod |
| `--task assembleRelease` | Build the release version, signed with the same debug key so it installs over debug builds. Other Gradle tasks run too, but nothing is downloaded |
| `--embed-keys` | Build your API keys into the APK (private use only; see below) |
| `--wipe` | Delete the build outputs from the pod afterwards; the next build is slower |

**API keys:** you enter them in the app after installing it, so the APK has none. To build them
in for your own use, add `--embed-keys`; the keys come from `OWM_API_KEY` and `CARTO_API_KEY` in
your environment or `~/.gradle/gradle.properties`. That APK is named `...-PRIVATE-KEYS.apk`.
Don't share it: anyone who has it can extract the keys. Add `--wipe` too, or the keys stay on
the pod in `/workspace/weather-widget/app/build`.

## 4. Install on your phone

The phone needs Android 17 or newer.

Either:

- **Use `--install`** with the phone connected by USB and USB debugging turned on
  (Settings → About phone → tap Build number 7 times → Developer options → USB debugging), or
- **Copy the APK to the phone** (AirDrop doesn't work with Android; use Google Drive,
  email or a USB cable), open it, and allow installing from that app when asked.

Then long-press the home screen → **Widgets** → **Weather Widget**. Open the app once to enter your API keys and location.

## What happens when

| Situation | What `build_apk.sh` does | Time |
| --- | --- | --- |
| New pod | Installs Java + SDK, downloads Gradle and libraries, builds | ~5 min |
| Pod stopped and restarted | Reinstalls Java (the SDK is still in `/workspace`), builds | ~1-2 min |
| Pod still running | Uploads changed files, builds | ~10-30 s |

Builds are signed with a debug key kept in `/workspace/.android`, so each new APK
installs over the previous one. If you make a new pod with a new volume, it gets a new key:
uninstall the old app from the phone first, and add the widget again.

## Troubleshooting

- **"Programs can't be run from /workspace"** (a warning, not an error): your volume doesn't
  allow running programs, so the SDK and Gradle's cache go in `/opt/android-build` on the
  container disk. Builds work, but after a pod restart the first one takes as long as on a
  new pod. Give the container disk 10 GB or more free. The signing key stays in `/workspace`.
- **"REMOTE HOST IDENTIFICATION HAS CHANGED"**: RunPod gave a new pod an old address.
  The script prints the command that clears it.
- **"Couldn't connect"**: check the IP and port in the Connect menu, that the pod is
  running, and that your key is in RunPod's settings (new keys reach running pods
  within about a minute).
- **Build errors**: the Gradle output is shown in full. Run again with `--clean` if
  something looks stale.
- **Stop the pod when you're done.** It keeps billing while it runs, even when idle.
