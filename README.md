# FA5 Vision

Live object boxes, lane overlay and a license-plate logger for the Civic's Android head unit, fed by the Redtiger F17 over Wi-Fi.

- **Objects**: YOLO11n (COCO): cars, trucks, buses, motorcycles, people, bikes, traffic lights and stop signs. Tracked across frames. The vehicle in your lane is marked **LEAD**, with time-to-collision.
- **Lanes**: a bird's-eye lane finder with a curved fit. The lane fills green and turns red when you drift. Lane-departure warning works above a speed you set, using the unit's GPS.
- **Forward collision warning**: a red **BRAKE** banner and a beep when the lead car's TTC drops under 2.2 s.
- **Plate logger**: a YOLOv9-t plate detector plus a CCT plate OCR model. Each plate is voted over several frames before it's logged. Each entry gets a timestamp, GPS, speed, vehicle type and a JPEG snapshot. The same plate is logged at most once every 5 minutes. You can export to `Downloads/FA5Vision/*.csv`.

- **Front + rear cameras**: the **VIEW** button switches between them. On first connect, the app finds every stream the F17 offers and asks which one is FRONT and which is REAR; you can skip the cabin one. The rear view gets objects, plates (mirrored reads are handled) and a "close behind" alert.
- **Built-in RTSP player** that copes with dashcam quirks (missing SPS/PPS in the stream description, TCP or UDP, H.264 or H.265). ExoPlayer is still there as a backup in **SET**.
- **Stream debug** (**SRC → Stream debug**) shows exactly what the camera answered.
- **Finds the dashcam on its own**: it joins the F17's Wi-Fi just for this app, finds the video stream, and remembers both. When you leave the app, the head unit goes back to your hotspot.
- **Easy to get to**: it can open itself when the head unit starts. Long-press the icon for **Plate log** and **Find dashcam** shortcuts.

Everything runs on the head unit with no internet: ONNX Runtime on the CPU, with optional NNAPI.

## FA5 Home: engine sound

**SOUND** on the FA5 Home screen plays another car's engine from your own revs, or adds effects to your real one. Twelve engines, each simulated cylinder by cylinder in real time (`home/src/main/cpp`), driven by rpm, throttle and manifold pressure from the OBD adapter. `SoundBrain.kt` predicts rpm between adapter replies so blips and rev matches land on time. It keeps playing in the background while CarPlay or any other app is open.

- Off-car tools: `tools/engine_sound` renders the simulator to audio and tests rev tracking against a pretend adapter; `tools/preview` draws the screens on a PC.
- **TUNE** has one tab per sound: exhaust, intake, turbo, blow-off, supercharger, burble, pops + bangs, mechanical. Each has its own sliders (burble: loudness, aggression, start rpm, length, tone, decel / shifts), and every car keeps its own settings. 100% is the real car; sounds a car never had can be added. `Fx` in `SoundBrain.kt` and `Synth::Fx` in `engine_synth.h` must stay in the same order.
- **MY K20** plays no engine at all. It only adds burble, pops, turbo, blow-off, supercharger and gear whine over the real car.
- **Output**: JBL over USB, car speakers, or both. The JBL is driven by the app's own USB audio driver (`usb_out.cpp`), because this head unit's USB audio never reaches the speaker. `tools/usb_out/test.cpp` runs it against a pretend speaker.
- **Loudness** (in the page's menu) is MAX by default: a look-ahead limiter and a sub-bass cut get the most out of a small party speaker. LOUDEST also trades deep bass for the range that carries and turns the JBL's USB volume all the way up. Natural keeps the real gap between idle and flat out.
- No recordings ship in the app. Real cars were only measured (tone balance and texture) so the simulator could be set to match; the reverb is generated too.
- Gas-flow and combustion equations come from [engine-sim](https://github.com/ange-yaghi/engine-sim) by Ange Yaghi (MIT, licence in `home/src/main/assets/engine_sound`).

## Build the APK (pick one)

**A. GitHub (no PC setup needed)**
1. Make a new empty repo on GitHub, e.g. `fa5-vision`.
2. Upload everything in this folder. If the browser upload skips the hidden `.github` folder, use **Add file → Create new file**, name it `.github/workflows/build-apk.yml`, and paste that file in.
3. The **Actions** tab builds the APK automatically (about 5 min). When it's done, the APK is on the repo's **Releases** page as `FA5Vision.apk`.

**B. Android Studio on the Windows PC**
Open this folder and let Gradle sync. Then use **Build → Build APK(s)** (newer versions call it **Generate APKs**). The APK lands in `app/build/outputs/apk/`.

## Install on the head unit
1. Copy `FA5Vision.apk` to a USB stick, or download it in the head unit's browser.
2. Open it with the unit's file manager. If installs are blocked, allow **Install unknown apps** for the file manager (Settings → Apps → Special access). Some units hide this under the factory settings menu.
3. Grant Location when asked. The plate log and lane warnings use GPS.

## First run (one time)
1. Turn on the F17's Wi-Fi.
2. Open FA5 Vision and tap **Allow** for Location. Android needs that to see Wi-Fi networks.
3. Android asks once whether FA5 Vision can **connect** to the dashcam's network. Tap **Connect**. If it can't tell which network is the cam, it lists them; tap the F17's. If it asks for a password, the default is `12345678`.
4. It finds the video stream by itself. The HUD shows `WIFI <dashcam>` and then `LIVE`.
5. When it asks **"Open FA5 Vision when the car starts?"**, tap **Set it up** and turn on **Display over other apps**.
6. Park on a straight road. Go to **SET → Lane calibration**, turn on the guide, and drag the yellow trapezoid onto the lane lines.

After that, every drive is: start the car, and FA5 Vision opens and connects.

## CarPlay, hotspot and the dashcam
The head unit has one Wi-Fi radio. Your hotspot, wireless CarPlay and the dashcam all want it, and only one can have it at a time. That's why CarPlay quits when the unit is on your hotspot.

**The fix is wired CarPlay.** Plug the iPhone into the head unit's USB with a data cable:
- CarPlay runs over the cable. Maps, Spotify and calls use your phone's own data.
- The head unit's Wi-Fi is free for the dashcam.
- FA5 Vision needs no internet at all.
- The **CAR PLAY** button in FA5 Vision jumps straight back to CarPlay. The first tap asks which app is CarPlay on your unit; long-press the button to change it.

- FA5 Vision only borrows the Wi-Fi while it's on screen. About 20 seconds after you switch away, the head unit rejoins your hotspot automatically.
- Most of these head units have one Wi-Fi connection. That means the hotspot pauses while FA5 Vision is open. **SET** tells you if your unit can hold both at once.
- Wired CarPlay or Android Auto isn't affected, because it uses your phone's own data over the cable.

## Easy access
- Pin FA5 Vision to the head unit's home dock.
- Long-press the icon for **Plate log** and **Find dashcam**.
- Most units sleep instead of rebooting. If you leave FA5 Vision open when you turn the car off, it's on screen next drive.

## If it can't find the dashcam
- Find the URL another way. On a phone joined to the F17's Wi-Fi, try VLC → Open Network Stream with `rtsp://192.168.1.254/` or `http://192.168.1.254:8192`. Whatever plays there goes in **SRC → Enter stream URL**.
- **Wireless CarPlay / Android Auto** and the dashcam link fight over the unit's Wi-Fi radio. Use wired CarPlay while this runs.
- **SRC → Find dashcam automatically** starts the whole search over. **SET → Pick a different dashcam network** forgets the saved one.
- Fallback 1: a cheap USB UVC dashcam or webcam, via **SRC → USB / head-unit camera**. This works if the unit exposes it to apps.
- Fallback 2: **SRC → Video file**. This runs the whole pipeline on a recording from the F17's SD card. It's also the best way to sweep plates, because recordings are much sharper than the live preview.

## Tuning
| Setting | Effect |
|---|---|
| Detector size 384 / 448 / 512 | Smaller is faster; bigger catches smaller or farther objects |
| CPU threads | Usually 4 is best on 8-core units |
| NNAPI | Can be faster or slower depending on the chip. Try it and watch the `det ms` number on the HUD |
| Capture width 960 / 1280 / 1920 | The size frames are pulled from the stream at. Higher helps plates |
| Plate min confidence | Raise it if junk reads get logged; lower it if real plates are missed |
| Read plates every N frames | Raise it if the FPS drops too much |

## Where things are stored
- `Android/data/com.fa5.vision/files/plates/plates.csv`
- `Android/data/com.fa5.vision/files/plates/YYYYMMDD/HHMMSS_PLATE.jpg`

## Limits to know
- The live preview stream is lower resolution than the recordings. Live plate reads are reliable at close range, like at a light or 1–3 car lengths back. For more distant plates, use file mode.
- The app has to be on screen to process frames. It can run in split-screen if the unit supports it.
- The lane finder is classic computer vision. It needs visible paint and gets weak in rain at night, on worn lines and in snow.
- These alerts are an aid, not a safety system.

## Code map
`app/src/main/java/com/fa5/vision/`
- `MainActivity` – UI, sources, settings, GPS, plate panel
- `RtspLite` / `RtspSource` – built-in RTSP client and hardware decoder, plus the Stream debug log
- `Sources` – RTSP through Media3 (in-app, so it follows the dashcam link), file playback, Camera2, MJPEG
- `CamWifi` – joins the dashcam Wi-Fi for this app only and hands it back to the hotspot
- `BootReceiver` – opens the app when the head unit starts
- `StreamScanner` – finds the dashcam stream (RTSP DESCRIBE probe plus MJPEG probe)
- `VisionEngine` – the per-frame pipeline
- `Detector` – YOLO11n, decode and NMS
- `LaneDetector` – the bird's-eye lane finder
- `PlateReader` – plate detector and OCR
- `Tracker` – tracking, TTC and plate voting
- `PlateLogger` – CSV, snapshots, export
- `OverlayView` – all drawing

Models are in `app/src/main/assets/models/`:
- `yolo11n.onnx`: Ultralytics YOLO11n, AGPL-3.0
- `plate_det_256.onnx`: open-image-models YOLOv9-t
- `plate_ocr.onnx`: fast-plate-ocr cct-xs-v2-global
