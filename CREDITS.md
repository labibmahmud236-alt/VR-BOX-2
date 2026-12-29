# Credits — VR Box Player

## 360° scenes

All 12 environments are **real equirectangular 360° panoramas** from
[Poly Haven](https://polyhaven.com), licensed **CC0** (public domain).
Downloaded as tonemapped JPG (8192×4096) and resized down to 4096×2048.
No image was generated, drawn, or stretched from a flat photo.

Full per-scene table (title, author, source page, direct file, license,
original dimensions) and honest caveats: [docs/scene-credits.md](docs/scene-credits.md)

Summary: Secluded Beach • Wasteland Clouds (Pure Sky) • Blaubeuren Church
Square • Homecoming Center Rooftop • Monbachtal Riverbank • Table Mountain 1 •
Rainforest Trail • Cobblestone Street Night • Satara Night (No Lamps) •
Rogland Sunset • Lakeside Sunrise • Pretville Cinema — all CC0 via Poly Haven.

Note on "above the clouds": no genuine above-the-clouds equirectangular
panorama ≥4096 px wide with a compatible license was found on Poly Haven or
Wikimedia Commons (flat 2:1 cloud-sea photos were rejected rather than
stretched). The bundled scene is a real pure-sky cloudy sunset, labelled
honestly in-app as "মেঘলা আকাশ / Cloudy Sky". See docs/scene-credits.md.

## Hand tracking model

`hand_landmarker.task` — MediaPipe Hand Landmarker (float16), Google,
Apache License 2.0. https://developers.google.com/mediapipe

## Libraries

- Mozilla GeckoView (browser engine + WebExtensions) — MPL 2.0
- AndroidX Media3 ExoPlayer — Apache 2.0
- AndroidX CameraX — Apache 2.0
- MediaPipe Tasks Vision — Apache 2.0
- Kotlin — Apache 2.0
